package logicassist;

import arc.*;
import arc.graphics.*;
import arc.input.*;
import arc.math.*;
import arc.scene.*;
import arc.scene.actions.*;
import arc.scene.event.*;
import arc.scene.style.*;
import arc.scene.ui.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.logic.*;
import mindustry.logic.LCanvas.*;
import mindustry.logic.LStatements.*;
import mindustry.ui.*;

import java.lang.reflect.*;

/**
 * 为 JumpStatement 积木注入跳转导航功能：
 * 非紧凑模式下在积木内容区注入 JUMP 按钮；紧凑模式下支持点击积木标题栏直接跳转。
 *
 * <p>点击后平滑滚动到跳转目标积木并闪烁高亮。
 *
 * <p>致谢：MindustryX ({@code https://github.com/TinyLake/MindustryX})
 */
public class JumpButtonHook implements CanvasHook{

    private static final String MARKER = "la_jump";
    private static final String TITLE_MARKER = "la_jump_title";
    private static final TextButton.TextButtonStyle jumpStyle;
    private static Boolean isMindustryX;
    private static int frameCounter = 0;

    // 共享的紧凑模式标题背景，避免为每个 JumpStatement 重复创建 Drawable 实例
    private static BaseDrawable titleBg;

    static{
        TextButton.TextButtonStyle style = Styles.defaultt;
        try{
            Field f = Styles.class.getDeclaredField("grayt");
            style = (TextButton.TextButtonStyle)f.get(null);
        }catch(Throwable ignored){}
        jumpStyle = style;
    }

    @Override
    public void afterAct(LCanvas canvas, float delta){
        inject(canvas);
    }

    static boolean isMindustryX(){
        if(isMindustryX == null){
            try{
                Class.forName("mindustryX.Hooks");
                isMindustryX = true;
            }catch(ClassNotFoundException e){
                isMindustryX = false;
            }
        }
        return isMindustryX;
    }

    private static BaseDrawable getTitleBackground(){
        if(titleBg == null){
            titleBg = (BaseDrawable)((TextureRegionDrawable)Tex.whiteui).tint(0, 0, 0, 0.4f);
            titleBg.setTopHeight(Scl.scl(4f));
            titleBg.setBottomHeight(Scl.scl(4f));
        }
        return titleBg;
    }

    public static void inject(LCanvas canvas){
        if(canvas == null || canvas.statements == null) return;
        if(frameCounter++ % 20 != 0) return;

        boolean compact = LCanvas.isCompact();

        // 非紧凑模式下，MindustryX 桌面端与横屏模式已内置 JUMP 按钮
        if(!compact && isMindustryX() && (!Vars.mobile || !Core.graphics.isPortrait())) return;

        for(Element child : canvas.statements.getChildren()){
            if(!(child instanceof StatementElem elem) || !(elem.st instanceof JumpStatement jump)) continue;
            if(compact){
                injectTitleJump(elem, jump);
            }else{
                injectJumpButton(elem, jump);
            }
        }
    }

    /** 紧凑模式下将 JumpStatement 标题标签配置为可点击跳转按钮（行号文本由原版自动更新）。 */
    private static void injectTitleJump(StatementElem elem, JumpStatement jump){
        Label title = elem.find("statement-name");
        if(title == null) return;

        if(!JumpLineColor.isJumpTitleButtonEnabled()){
            if(TITLE_MARKER.equals(title.userObject)){
                title.touchable = Touchable.disabled;
            }
            return;
        }

        if(!TITLE_MARKER.equals(title.userObject)){
            title.userObject = TITLE_MARKER;
            title.touchable = Touchable.enabled;

            Label.LabelStyle newStyle = new Label.LabelStyle(title.getStyle());
            newStyle.background = getTitleBackground();
            title.setStyle(newStyle);

            title.addListener(new ClickListener(){
                @Override
                public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                    boolean result = super.touchDown(event, x, y, pointer, button);
                    if(result) event.stop();
                    return result;
                }

                @Override
                public void clicked(InputEvent event, float x, float y){
                    doJump(jump);
                }
            });
        }else{
            title.touchable = Touchable.enabled;
        }
    }

    private static void injectJumpButton(StatementElem elem, JumpStatement jump){
        for(Element child : elem.getChildren()){
            if(!(child instanceof Table contentTable)) continue;
            int jumpButtonIndex = findJumpButtonIndex(contentTable);
            if(jumpButtonIndex < 0 || hasJumpButton(contentTable)) return;

            TextButton btn = new TextButton("JUMP", jumpStyle);
            btn.clicked(() -> doJump(jump));
            btn.name = MARKER;

            // 添加到末尾后移动到原版 JumpButton（箭头节点）之前
            Cell<TextButton> cell = contentTable.add(btn).width(80f);
            Seq<Cell<?>> cells = LogicUtils.cellsOf(contentTable);
            cells.pop();
            cells.insert(jumpButtonIndex, cell);
            return;
        }
    }

    private static int findJumpButtonIndex(Table table){
        Seq<Cell<?>> cells = LogicUtils.cellsOf(table);
        for(int i = 0; i < cells.size; i++){
            if(cells.get(i).get() instanceof LCanvas.JumpButton) return i;
        }
        return -1;
    }

    private static boolean hasJumpButton(Table table){
        for(Cell<?> cell : table.getCells()){
            Element e = cell.get();
            if(!(e instanceof Button)) continue;
            if(MARKER.equals(e.name)) return true;
            if(e instanceof TextButton tb && tb.getText().toString().equalsIgnoreCase("JUMP")){
                return true;
            }
        }
        return false;
    }

    public static void doJump(JumpStatement jump){
        if(jump == null) return;
        StatementElem dest = jump.dest;
        if(dest == null || dest.parent == null || dest.parent.parent == null) return;
        if(!(dest.parent.parent.parent instanceof ScrollPane scroll)) return;

        // 复位 ScrollPane 的惯性滑动与手势状态，使 setScrollY 触发平滑过渡动画
        scroll.cancel();
        scroll.fling(0, 0, 0);
        scroll.setVelocityY(0);

        float targetY = Mathf.clamp(scroll.getMaxY() - dest.y + scroll.getHeight() * 0.5f, 0, scroll.getMaxY());
        scroll.setScrollY(targetY);

        jump.saveUI();

        Color catColor = dest.st.category().color;
        flashElement(dest, catColor);
        if(dest.getChildren().any()){
            flashElement(dest.getChildren().first(), catColor);
        }
    }

    private static void flashElement(Element elem, Color baseColor){
        elem.clearActions();
        elem.addAction(Actions.repeat(2, Actions.sequence(
            Actions.color(Pal.placing, 0.5f, Interp.smooth),
            Actions.color(baseColor, 0.5f, Interp.smooth)
        )));
    }
}
