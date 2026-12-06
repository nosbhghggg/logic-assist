package logicassist;

import arc.struct.*;
import mindustry.logic.*;

/**
 * 继承原版 LCanvas，按序分发 act/draw 生命周期钩子。
 */
public class LogicCanvas extends LCanvas{

    private final Seq<CanvasHook> hooks = Seq.with(
        new BoxSelect(),
        new JumpButtonHook(),
        new JumpLineColor(),
        new LabelCopy()
    );

    public LogicCanvas(){
        super();
    }

    @Override
    public void rebuild(){
        BoxSelect.resetState(this);
        super.rebuild();
    }

    @Override
    public void act(float delta){
        for(int i = 0; i < hooks.size; i++){
            hooks.get(i).beforeAct(this, delta);
        }
        super.act(delta);
        for(int i = 0; i < hooks.size; i++){
            hooks.get(i).afterAct(this, delta);
        }
    }

    @Override
    public void draw(){
        for(int i = 0; i < hooks.size; i++){
            hooks.get(i).beforeDraw(this);
        }
        super.draw();
        for(int i = 0; i < hooks.size; i++){
            hooks.get(i).afterDraw(this);
        }
    }
}
