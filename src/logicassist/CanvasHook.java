package logicassist;

import mindustry.logic.LCanvas;

/**
 * LogicCanvas 生命周期扩展点接口。
 *
 * <p>LogicCanvas 在 act/draw 中按注册顺序依次调用各阶段方法。
 */
public interface CanvasHook{

    /** super.act() 之前调用，用于保存原版行为可能覆盖的状态。 */
    default void beforeAct(LCanvas canvas, float delta){}

    /** super.act() 之后调用，用于更新状态、行号或注入 UI 组件。 */
    default void afterAct(LCanvas canvas, float delta){}

    /** super.draw() 之前调用，用于绘制位于积木下方的元素（如插入位置指示器）。 */
    default void beforeDraw(LCanvas canvas){}

    /** super.draw() 之后调用，用于绘制覆盖在积木上方的元素（如高亮框、彩色滚动条）。 */
    default void afterDraw(LCanvas canvas){}
}
