package logicassist;

import arc.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.math.*;
import arc.scene.*;
import arc.scene.actions.Actions;
import arc.scene.event.*;
import arc.scene.ui.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.core.GameState;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.logic.*;
import mindustry.logic.LExecutor.*;
import mindustry.ui.*;
import mindustry.ui.dialogs.*;

import java.lang.reflect.*;

/**
 * 逻辑编辑器「变量」面板增强：
 * 根据当前变量文本长度与屏幕尺寸动态限制面板宽度（短变量紧凑贴合、超长变量限制在舒适阅读上限内），
 * 超出上限的变量名与数值单行自动以 "..." 省略截断，点击可复制完整原始文本并弹出浮动提示。
 */
public class VariablePanelHook{

    private static boolean installed = false;

    private static final Field executorField = LogicUtils.reflectField(LogicDialog.class, "executor");
    private static final Field globalsDialogField = LogicUtils.reflectField(LogicDialog.class, "globalsDialog");
    private static final Field listenersField = LogicUtils.reflectField(Element.class, "listeners");

    // 供周期刷新计算类型颜色复用的临时 Color，避免每帧分配对象
    private static final Color tmpTypeColor = new Color();

    // 供测量变量名实际像素宽度以动态收敛列宽的共享 GlyphLayout
    private static final GlyphLayout measureLayout = new GlyphLayout();

    /**
     * 单行省略号标签：getPrefWidth 与 getMinWidth 均返回 0，
     * 使外层 Table 按显式指定的列宽布局，并在文本超出列宽时自动以 "..." 截断。
     */
    private static class EllipsisLabel extends Label{
        EllipsisLabel(CharSequence text, LabelStyle style){
            super(text, style);
            setEllipsis("...");
        }

        @Override
        public float getPrefWidth(){
            return 0f;
        }

        @Override
        public float getMinWidth(){
            return 0f;
        }
    }

    @SuppressWarnings("unchecked")
    private static void removeClickListeners(Element btn){
        if(listenersField == null) return;
        try{
            Seq<EventListener> listeners = (Seq<EventListener>)listenersField.get(btn);
            for(int i = listeners.size - 1; i >= 0; i--){
                if(listeners.get(i) instanceof ClickListener){
                    listeners.remove(i);
                }
            }
        }catch(Throwable t){
            Log.err("[LogicAssist] Failed to remove vanilla click listener", t);
        }
    }

    /** 将逻辑对话框中「变量」按钮的点击回调替换为模组自适应变量面板。 */
    public static void install(){
        if(installed) return;
        try{
            LogicDialog dialog = Vars.ui.logic;
            if(dialog == null || dialog.buttons == null) return;

            dialog.shown(() -> Core.app.post(VariablePanelHook::patchButton));
            patchButton();

            installed = true;
            Log.info("[LogicAssist] Variable panel button patched.");
        }catch(Throwable t){
            Log.err("[LogicAssist] Failed to patch variable panel", t);
        }
    }

    private static void patchButton(){
        LogicDialog dialog = Vars.ui != null ? Vars.ui.logic : null;
        if(dialog == null || dialog.buttons == null) return;

        if(!(dialog.buttons.find("variables") instanceof TextButton btn)) return;

        removeClickListeners(btn);
        btn.clicked(VariablePanelHook::show);
    }

    public static void show(){
        LogicDialog dialog = Vars.ui.logic;
        if(dialog == null) return;

        if(!dialog.shouldShowVariables()){
            showGlobals(dialog);
            return;
        }

        LExecutor executor = getExecutor(dialog);
        if(executor == null || executor.vars.length == 0) return;

        boolean wasPaused = Vars.state.isPaused();
        var d = new BaseDialog("@variables"){
            void addResizeListener(Runnable listener){
                onResize(listener);
            }
        };
        d.hidden(() -> {
            if(!wasPaused && !Vars.net.active() && !Vars.state.isMenu()){
                Vars.state.set(GameState.State.paused);
            }
        });
        d.shown(() -> {
            if(!wasPaused && !Vars.net.active() && !Vars.state.isMenu()){
                Vars.state.set(GameState.State.playing);
            }
        });

        // 不在 pane 上使用 grow()，使面板宽度随动态计算的列宽自然居中收拢，避免横向撑满屏幕导致色条分离
        ScrollPane pane = d.cont.pane(p -> buildPanel(p, executor)).get();
        pane.setScrollingDisabled(true, false);

        d.addResizeListener(() -> {
            if(pane.getWidget() instanceof Table p){
                p.clearChildren();
                buildPanel(p, executor);
            }
        });

        d.addCloseButton();
        d.buttons.button("@logic.globals", Icon.list, () -> showGlobals(dialog)).size(210f, 64f);

        d.show();
    }

    private static void showGlobals(LogicDialog dialog){
        if(globalsDialogField == null) return;
        try{
            BaseDialog globals = (BaseDialog)globalsDialogField.get(dialog);
            if(globals != null) globals.show();
        }catch(Throwable t){
            Log.err("[LogicAssist] Failed to show globals dialog", t);
        }
    }

    private static LExecutor getExecutor(LogicDialog dialog){
        if(executorField == null) return null;
        try{
            return (LExecutor)executorField.get(dialog);
        }catch(Throwable t){
            Log.err("[LogicAssist] Failed to read LogicDialog.executor", t);
            return null;
        }
    }

    private static void copyWithFeedback(String text, float stageX, float stageY){
        Core.app.setClipboardText(text);
        showCopyBubble(stageX, stageY);
    }

    /** 在点击位置下方显示上浮渐隐的"已复制"浮动提示。 */
    private static void showCopyBubble(float x, float y){
        Label label = new Label(Core.bundle.get("la.var.copied"), Styles.outlineLabel);
        label.touchable = Touchable.disabled;
        label.pack();
        float bx = Mathf.clamp(x - label.getWidth() / 2f, 4f, Core.graphics.getWidth() - label.getWidth() - 4f);
        float by = Math.max(4f, y - label.getHeight() - 6f);
        label.setPosition(bx, by);
        label.setColor(Color.lightGray);
        Core.scene.add(label);
        label.actions(
            Actions.parallel(
                Actions.moveBy(0f, 12f, 0.9f, Interp.fade),
                Actions.sequence(
                    Actions.delay(0.5f),
                    Actions.fadeOut(0.4f),
                    Actions.remove()
                )
            )
        );
    }

    /**
     * 构建动态宽度限制的单行变量列表：
     * 1. 根据当前所有非常量变量名的实际最长像素宽度动态收敛变量名列宽（短变量不留大片空白，超长变量限制在上限内并显示 "..."）；
     * 2. 面板总宽不加 growX()，使左侧阴影立体色条与变量名、值、类型主体严密贴合，绝不分离。
     */
    private static void buildPanel(Table p, LExecutor executor){
        float screenW = Core.graphics.getWidth();
        boolean compact = Core.graphics.isPortrait() || LCanvas.isCompact() || screenW < Scl.scl(680f);

        p.margin(compact ? 6f : 10f).marginRight(compact ? 10f : 16f);
        p.table(Tex.button, t -> {
            t.defaults().fillX().height(45f);

            float stub = 8f, mul = 0.5f, pad = 4f;
            // 类型列宽度（窄屏紧凑，宽屏与原版 minWidth(120f) 一致）
            float typeW = compact ? 92f : 120f;

            // 扣除固定结构开销后，当前屏幕所能容纳的 [变量名 + 变量值] 最大总逻辑宽度（未乘 Scl.scl，由 Table.width 自动缩放）
            float fixedLogical = stub * 3f + pad * 2f + typeW + (compact ? 48f : 84f);
            float availLogical = Math.max(180f, screenW / Scl.scl(1f) - fixedLogical);

            // 动态宽度上限：加长变量名（上限 340）与变量值（上限 340）的可读长度，同时在小屏上按可用宽度自动收敛
            float maxNameLimit = Math.min(340f, availLogical * 0.46f);
            float minNameLimit = Math.min(130f, maxNameLimit);
            float valCol = Math.min(340f, availLogical - maxNameLimit);

            // 实测当前所有变量名的最大自然宽度，实现动态宽度贴合（短变量保持适度基准宽，长变量扩展至上限后截断）
            Font font = Styles.outlineLabel.font;
            float maxMeasuredName = 0f;
            for(var s : executor.vars){
                if(s.constant) continue;
                measureLayout.setText(font, " " + s.name + " ");
                float logicalW = measureLayout.width / Scl.scl(1f) + 12f;
                if(logicalW > maxMeasuredName) maxMeasuredName = logicalW;
            }
            float nameCol = Mathf.clamp(maxMeasuredName, minNameLimit, maxNameLimit);

            Color varColor = Pal.gray;
            Color stubColor = varColor.cpy().mul(mul);

            for(var s : executor.vars){
                if(s.constant) continue;

                // 1. 变量名左侧立体阴影色条（与右侧 stack 零间距紧贴）
                t.add(new Image(Tex.whiteui, stubColor)).width(stub).fillY();

                // 2. 变量名列：动态限制宽度，超长单行自动 "..."，点击复制完整变量名
                EllipsisLabel nameLabel = new EllipsisLabel(" " + s.name + " ", Styles.outlineLabel);
                nameLabel.setColor(Pal.accent);
                nameLabel.addListener(new ClickListener(){
                    @Override
                    public void clicked(InputEvent event, float x, float y){
                        copyWithFeedback(s.name, event.stageX, event.stageY);
                    }
                });
                t.stack(new Image(Tex.whiteui, varColor), nameLabel)
                    .width(nameCol).fillY().padRight(pad);

                // 3. 变量值左侧立体阴影色条
                t.add(new Image(Tex.whiteui, stubColor)).width(stub).fillY();

                // 4. 变量值列：动态限制宽度，超长单行自动 "..."，点击复制完整未截断的值
                addValueCell(t, s).width(valCol).fillY().padRight(pad);

                // 5. 变量类型左侧立体阴影色条 + 类型列
                addTypeCell(t, s, mul, typeW);

                t.row();
                t.add().growX().colspan(6).height(4f).row();
            }
        });
    }

    private static Cell<?> addValueCell(Table t, LVar s){
        return t.table(Tex.pane, out -> {
            float period = 15f;
            float[] counter = {-1f};
            String[] fullValue = {""};
            EllipsisLabel label = new EllipsisLabel("", Styles.outlineLabel);
            out.add(label).padLeft(4f).padRight(4f).growX();

            label.update(() -> {
                if(counter[0] < 0 || (counter[0] += Time.delta) >= period){
                    String text = s.isobj ? PrintI.toString(s.objval)
                        : Math.abs(s.numval - Math.round(s.numval)) < 0.00001
                        ? String.valueOf(Math.round(s.numval)) : String.valueOf(s.numval);
                    fullValue[0] = text;
                    if(!label.textEquals(text)){
                        label.setText(text);
                        if(counter[0] >= 0f){
                            label.actions(Actions.color(Pal.accent), Actions.color(Color.white, 0.2f));
                        }
                    }
                    counter[0] = 0f;
                }
            });
            label.act(1f);
            label.addListener(new ClickListener(){
                @Override
                public void clicked(InputEvent event, float x, float y){
                    copyWithFeedback(fullValue[0], event.stageX, event.stageY);
                }
            });
        });
    }

    private static void addTypeCell(Table t, LVar s, float mul, float typeW){
        Image stubImg = new Image(Tex.whiteui, LogicDialog.typeColor(s, new Color()).mul(mul));
        t.add(stubImg).width(8f).fillY();

        Image bgImg = new Image(Tex.whiteui, LogicDialog.typeColor(s, new Color()));
        String initialType = " " + LogicDialog.typeName(s) + " ";
        EllipsisLabel typeLabel = new EllipsisLabel(initialType, Styles.outlineLabel);

        float[] timer = {0f};
        bgImg.update(() -> {
            if((timer[0] += Time.delta) >= 15f){
                timer[0] = 0f;
                LogicDialog.typeColor(s, tmpTypeColor);
                bgImg.setColor(tmpTypeColor);
                stubImg.setColor(tmpTypeColor.r * mul, tmpTypeColor.g * mul, tmpTypeColor.b * mul, 1f);
                String cur = " " + LogicDialog.typeName(s) + " ";
                if(!typeLabel.textEquals(cur)){
                    typeLabel.setText(cur);
                }
            }
        });

        t.stack(bgImg, typeLabel).width(typeW).fillY();
    }
}
