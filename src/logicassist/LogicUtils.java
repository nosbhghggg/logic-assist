package logicassist;

import arc.*;
import arc.scene.*;
import arc.scene.style.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.logic.*;
import mindustry.logic.LCanvas.*;
import mindustry.logic.LStatements.*;

import java.lang.reflect.*;

/**
 * 逻辑画布与反射操作公共工具。
 */
public final class LogicUtils{

    // WidgetGroup.needsLayout 字段：用于在拖动积木期间抑制自动重布局
    private static final Field needsLayoutField = reflectField(WidgetGroup.class, "needsLayout");

    private LogicUtils(){}

    /**
     * 获取指定类的声明字段并解除访问限制，失败时记录日志并返回 null。
     */
    public static Field reflectField(Class<?> type, String name){
        try{
            Field f = type.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        }catch(Throwable t){
            Log.warn("[LogicAssist] Failed to access field @.@", type.getSimpleName(), name);
            return null;
        }
    }

    /**
     * 将 WidgetGroup 的 needsLayout 重置为 false，防止下一阶段 validate() 触发重布局。
     */
    public static void clearNeedsLayout(WidgetGroup group){
        if(group == null || needsLayoutField == null) return;
        try{
            needsLayoutField.setBoolean(group, false);
        }catch(Throwable ignored){}
    }

    /**
     * 获取 Table 的单元格列表（封装原始类型到通配符泛型的转换）。
     */
    @SuppressWarnings("unchecked")
    public static Seq<Cell<?>> cellsOf(Table table){
        return (Seq<Cell<?>>)(Seq<?>)table.getCells();
    }

    /**
     * 获取模组自定义图标（优先使用图集内置的 alphaaaa 贴图，缺失时回退到 fallback）。
     */
    public static Drawable modIcon(Drawable fallback){
        if(Core.atlas != null && Core.atlas.has("alphaaaa")){
            return new TextureRegionDrawable(Core.atlas.find("alphaaaa"));
        }
        return fallback;
    }

    /**
     * 获取当前逻辑对话框中的画布实例。
     */
    public static LCanvas getCanvas(){
        return Vars.ui != null && Vars.ui.logic != null ? Vars.ui.logic.canvas : null;
    }

    /**
     * 从任意子元素向上查找所属的 StatementElem，未找到时返回 null。
     */
    public static StatementElem findStatementElem(Element elem){
        Element cur = elem;
        while(cur != null){
            if(cur instanceof StatementElem se) return se;
            cur = cur.parent;
        }
        return null;
    }

    /**
     * 对画布中的所有语句调用 saveUI()，将 UI 状态（如跳转目标积木引用）同步到语句数据字段。
     */
    public static void saveUIAll(LCanvas canvas){
        if(canvas == null || canvas.statements == null) return;
        for(Element child : canvas.statements.getChildren()){
            if(child instanceof StatementElem se){
                if(se.st instanceof JumpStatement js && (js.dest == null || js.dest.parent == null)){
                    js.destIndex = -1;
                }else{
                    se.st.saveUI();
                }
            }
        }
    }
}
