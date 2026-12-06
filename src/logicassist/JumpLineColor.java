package logicassist;

import arc.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.scene.*;
import arc.scene.style.*;
import arc.scene.ui.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.logic.*;
import mindustry.logic.LStatements.*;
import mindustry.mod.*;
import mindustry.ui.dialogs.*;

import java.util.*;

/**
 * 跳转线着色与模组设置管理。
 *
 * <p>跳转线着色模式：0=关闭（原版白色），1=分散色（黄金角度 HSV），2=积木色（目标积木类别颜色提亮 1.4 倍）。
 */
public class JumpLineColor implements CanvasHook{

    public static final String SETTING_JUMP_COLOR_MODE = "la-jump-color-mode";
    public static final String SETTING_SCROLLBAR_MODE = "la-scrollbar-mode";
    public static final String SETTING_HOVER_EXPAND = "la-hover-expand";
    public static final String SETTING_JUMP_TITLE_BUTTON = "la-jump-title-button";

    private static final String MARKER = "la-jump-color-patched";
    private static final float GOLDEN_ANGLE = 137.508f;

    private static final IntMap<Color> indexColorCache = new IntMap<>();
    private static final Map<String, Color> blockColorCache = new HashMap<>();

    // 缓存设置项数值，在每帧 beforeAct 中统一同步，避免每条 JumpCurve 在每帧 update 中重复查询 Settings 哈希表
    private static int cachedJumpColorMode = 2;
    private static int cachedScrollbarMode = 1;
    private static float cachedHoverExpandRatio = 1.0f;
    private static boolean cachedJumpTitleButton = true;

    @Override
    public void beforeAct(LCanvas canvas, float delta){
        refreshSettingsCache();
    }

    @Override
    public void afterDraw(LCanvas canvas){
        patchAllCurves(canvas);
    }

    /** 每帧在 beforeAct 中同步一次设置项缓存。 */
    public static void refreshSettingsCache(){
        if(Core.settings == null) return;
        cachedJumpColorMode = Core.settings.getInt(SETTING_JUMP_COLOR_MODE, 2);
        cachedScrollbarMode = Core.settings.getInt(SETTING_SCROLLBAR_MODE, 1);
        cachedHoverExpandRatio = Core.settings.getInt(SETTING_HOVER_EXPAND, 10) / 10f;
        cachedJumpTitleButton = Core.settings.getBool(SETTING_JUMP_TITLE_BUTTON, true);
    }

    /** 滚动条模式：0=关闭，1=上色，2=上色+悬浮跳。 */
    public static boolean isScrollbarColorEnabled(){
        return cachedScrollbarMode >= 1;
    }

    public static boolean isScrollbarHoverJumpEnabled(){
        return cachedScrollbarMode >= 2;
    }

    /** 拖动积木时悬浮滚动条的变粗倍率（1.0 ~ 2.0）。 */
    public static float getHoverExpandRatio(){
        return cachedHoverExpandRatio;
    }

    /** 紧凑模式下 Jump 积木标题是否作为点击跳转按钮。 */
    public static boolean isJumpTitleButtonEnabled(){
        return cachedJumpTitleButton;
    }

    /** 按目标积木索引生成黄金角度 HSV 颜色，使相邻索引的目标颜色差异最大化。 */
    public static Color colorForIndex(int index){
        Color cached = indexColorCache.get(index);
        if(cached != null) return cached;

        Color c = new Color();
        // Color.fromHsv 不修改 alpha 分量，需显式设置 a = 1.0
        c.fromHsv(((index * GOLDEN_ANGLE) % 360f + 360f) % 360f, 0.7f, 1.0f);
        c.a = 1.0f;
        indexColorCache.put(index, c);
        return c;
    }

    /** 将颜色提亮 1.4 倍并保持不透明。 */
    public static Color brighten(Color src){
        Color c = new Color(src);
        c.mul(1.4f);
        c.a = 1.0f;
        return c;
    }

    public static Color getColorForTarget(LCanvas.StatementElem dest){
        int mode = cachedJumpColorMode;
        if(mode == 0) return Color.white;

        if(mode == 2){
            LStatement st = dest.st;
            if(st != null){
                LCategory cat = st.category();
                if(cat != null && cat.color != null){
                    return blockColorCache.computeIfAbsent(cat.name, k -> brighten(cat.color));
                }
            }
            return Color.white;
        }

        return colorForIndex(dest.index);
    }

    /** 为单个 JumpCurve 注入着色更新回调，在每帧 act 时根据目标积木更新颜色。 */
    public static void patchCurve(LCanvas.JumpCurve curve){
        if(curve == null || MARKER.equals(curve.userObject)) return;
        curve.userObject = MARKER;

        curve.update(() -> {
            if(cachedJumpColorMode == 0) return;

            LCanvas.JumpButton button = curve.button;
            if(button == null || button.elem == null || button.elem.st == null) return;

            LCanvas.StatementElem dest = (button.elem.st instanceof JumpStatement jump) ? jump.dest : null;

            // 原版 JumpButton.update 在悬停时已将 button.color 设为 hoverColor (Pal.place)，非悬停时设为 Color.white；
            // 直接判断是否为 hoverColor 即可获知悬停态，省去每条曲线每帧重复执行 hasMouse() 的坐标逆变换与碰撞检测
            if(dest == null || dest.parent == null){
                button.color.set(Color.white);
            }else if(!button.color.equals(Pal.place)){
                button.color.set(getColorForTarget(dest));
                button.color.a = 1.0f;
            }

            ImageButton.ImageButtonStyle style = button.getStyle();
            if(style != null) style.imageUpColor = button.color;
        });
    }

    public static void patchAllCurves(LCanvas canvas){
        if(canvas == null || canvas.statements == null || canvas.statements.jumps == null) return;
        for(Element child : canvas.statements.jumps.getChildren()){
            if(child instanceof LCanvas.JumpCurve curve){
                patchCurve(curve);
            }
        }
    }

    /** 在游戏设置菜单中注册 "逻辑辅助" 设置分类。 */
    public static void setupSettings(){
        try{
            refreshSettingsCache();
            SettingsMenuDialog sd = Vars.ui.settings;
            if(sd == null) return;

            String localized = Core.bundle.get("la.settings");
            for(SettingsMenuDialog.SettingsCategory cat : sd.getCategories()){
                if(cat.name.equals("@la.settings") || cat.name.equals(localized)) return;
            }

            Mods.LoadedMod mod = Vars.mods != null ? Vars.mods.getMod(LogicAssistMod.class) : null;
            Drawable categoryIcon = (mod != null && mod.iconTexture != null)
                ? new TextureRegionDrawable(new TextureRegion(mod.iconTexture))
                : LogicUtils.modIcon(Icon.edit);

            sd.addCategory("@la.settings", categoryIcon, table -> {
                table.sliderPref(SETTING_JUMP_COLOR_MODE, 2, 0, 2, 1,
                    i -> Core.bundle.get("la.color.mode." + i), null);
                table.sliderPref(SETTING_SCROLLBAR_MODE, 1, 0, 2, 1,
                    i -> Core.bundle.get("la.scrollbar.mode." + i), null);
                table.sliderPref(SETTING_HOVER_EXPAND, 10, 10, 20, 1,
                    i -> (i / 10f) + "x", null);
                table.checkPref(SETTING_JUMP_TITLE_BUTTON, true);
            });
        }catch(Exception e){
            Log.warn("[LogicAssist] Failed to setup settings: @", e);
        }
    }

    public static void clearCache(){
        indexColorCache.clear();
        blockColorCache.clear();
    }
}
