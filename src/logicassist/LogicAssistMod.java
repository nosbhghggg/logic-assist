package logicassist;

import arc.*;
import arc.scene.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.game.EventType.*;
import mindustry.logic.*;
import mindustry.mod.*;

/**
 * Logic Assist 模组主入口。
 *
 * <p>在客户端加载完成后替换逻辑编辑器画布并初始化各功能模块。
 */
public class LogicAssistMod extends Mod{

    public LogicAssistMod(){
        Log.info("[LogicAssist] Mod constructor loaded.");
    }

    @Override
    public void loadContent(){
        Log.info("[LogicAssist] No content to load (UI-only mod).");
    }

    @Override
    public void init(){
        Events.on(ClientLoadEvent.class, e -> {
            Log.info("[LogicAssist] Client loaded, initializing features...");

            replaceCanvas();

            JumpLineColor.setupSettings();
            Vars.ui.logic.hidden(JumpLineColor::clearCache);
            BoxSelect.init();
            VariablePanelHook.install();

            Log.info("[LogicAssist] Initialization complete.");
        });
    }

    private void replaceCanvas(){
        try{
            LogicDialog dialog = Vars.ui.logic;
            LCanvas old = dialog.canvas;
            if(old instanceof LogicCanvas) return;

            // 记录原 canvas 在 children 中的索引，Cell.setElement 会把新元素追加到末尾，需恢复原始层级顺序
            int canvasIndex = Math.max(0, dialog.getChildren().indexOf(old, true));
            LogicCanvas lc = new LogicCanvas();

            boolean replaced = false;
            for(Cell<?> cell : dialog.getCells()){
                if(cell.get() == old){
                    cell.setElement(lc);
                    replaced = true;
                    break;
                }
            }

            if(replaced){
                dialog.canvas = lc;

                // 直接在 children 列表中移回原索引位置，避免触发 setScene 回调清空 JumpCurve
                Seq<Element> children = dialog.getChildren();
                int lastIdx = children.size - 1;
                if(canvasIndex != lastIdx){
                    children.remove(lastIdx);
                    children.insert(canvasIndex, lc);
                }

                Log.info("[LogicAssist] Canvas replaced with LogicCanvas.");
            }else{
                Log.err("[LogicAssist] Failed to find canvas cell!");
            }
        }catch(Throwable t){
            Log.err("[LogicAssist] Canvas replacement error:", t);
        }
    }
}
