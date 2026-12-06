package logicassist;

import arc.*;
import arc.scene.*;
import arc.scene.event.*;
import arc.scene.ui.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.gen.*;
import mindustry.logic.*;
import mindustry.logic.LCanvas.*;
import mindustry.logic.LStatements.*;
import mindustry.ui.*;

import java.lang.reflect.*;

/**
 * 标签复制：在逻辑编辑器"编辑"菜单中注入"标签复制"按钮，将代码以标签跳转形式导出到剪贴板。
 *
 * <p>mlog 原生支持 {@code L0:} 标签行与 {@code jump L0 ...} 标签跳转，
 * 导出的文本标签顶格、语句缩进 4 空格，可直接通过"从剪贴板加载"无损读回。
 */
public class LabelCopy implements CanvasHook{

    private static final String MARKER = "la_label_copy";

    // Cell.row 与 endRow 为包私有字段，移动单元格位置后需同步修正行号以保证 Table 布局正确
    private static final Field rowField = LogicUtils.reflectField(Cell.class, "row");
    private static final Field endRowField = LogicUtils.reflectField(Cell.class, "endRow");

    // 记录已扫描过的顶层对话框，避免每帧重复遍历同一对话框的 UI 树
    private static final Seq<Dialog> scannedDialogs = new Seq<>();

    // 记录上次已挂载监听的"编辑"按钮实例，避免每帧重复查找与遍历监听器列表
    private static Button lastEditButton = null;

    // 缓存本地化后的"复制到剪贴板"按钮文本
    private static String cachedCopyText = null;

    @Override
    public void afterAct(LCanvas canvas, float delta){
        inject(canvas);
    }

    public static void inject(LCanvas canvas){
        if(canvas == null || Vars.ui == null || Vars.ui.logic == null) return;
        attachEditListener(canvas);
        scanRootDialogs(canvas);
    }

    /** 在逻辑编辑器底部的"编辑"按钮上挂载点击监听，打开菜单后延迟一帧注入按钮。 */
    private static void attachEditListener(LCanvas canvas){
        // lastEditButton 仍在当前 buttons 表中时无需重新查找
        if(lastEditButton != null && lastEditButton.parent == Vars.ui.logic.buttons) return;

        if(!(Vars.ui.logic.buttons.find("edit") instanceof Button button)) return;
        lastEditButton = button;

        for(var listener : button.getListeners()){
            if(listener instanceof EditMenuListener) return;
        }
        button.addListener(new EditMenuListener(canvas));
    }

    private static class EditMenuListener extends ClickListener{
        private final LCanvas canvas;

        EditMenuListener(LCanvas canvas){
            this.canvas = canvas;
        }

        @Override
        public void clicked(InputEvent event, float x, float y){
            Core.app.post(() -> injectFromClick(canvas));
        }
    }

    private static void injectFromClick(LCanvas canvas){
        if(Core.scene == null) return;
        String copyText = copyButtonText();

        if(scanElements(Core.scene.getElements(), canvas, copyText, false)) return;

        TextButton nested = findButton(Vars.ui.logic, copyText);
        if(nested != null) injectButton(canvas, nested);
    }

    /** 轮询场景顶层新出现的对话框，发现包含"复制到剪贴板"按钮的菜单时注入"标签复制"按钮。 */
    private static void scanRootDialogs(LCanvas canvas){
        if(Core.scene == null) return;

        for(int i = scannedDialogs.size - 1; i >= 0; i--){
            if(scannedDialogs.get(i).parent == null) scannedDialogs.remove(i);
        }

        scanElements(Core.scene.getElements(), canvas, copyButtonText(), true);
    }

    private static boolean scanElements(Seq<Element> elements, LCanvas canvas, String copyText, boolean dedupe){
        for(int i = 0; i < elements.size; i++){
            if(!(elements.get(i) instanceof Dialog dialog) || dialog == Vars.ui.logic) continue;
            if(dedupe){
                if(scannedDialogs.contains(dialog)) continue;
                scannedDialogs.add(dialog);
            }

            TextButton copyBtn = findButton(dialog, copyText);
            if(copyBtn != null && injectButton(canvas, copyBtn)) return true;
        }
        return false;
    }

    private static String copyButtonText(){
        if(cachedCopyText == null){
            cachedCopyText = Core.bundle != null && Core.bundle.has("copy.clipboard")
                ? Core.bundle.get("copy.clipboard") : "@copy.clipboard";
        }
        return cachedCopyText;
    }

    private static boolean injectButton(LCanvas canvas, TextButton copyBtn){
        if(!(copyBtn.parent instanceof Table table)) return false;
        if(table.find(MARKER) != null) return true;

        table.row();

        TextButton[] ref = new TextButton[1];
        Cell<TextButton> cell = table.button("@la.copy.labels", Icon.tag, Styles.flatt,
            Icon.tag.imageSize() / Scl.scl(1f), () -> onCopy(canvas, ref[0])).marginLeft(12f);
        ref[0] = cell.get();
        cell.get().name = MARKER;

        table.row();

        Seq<Cell<?>> cells = LogicUtils.cellsOf(table);
        Cell<?> moved = cells.pop();
        int copyIdx = cells.indexOf(c -> c.get() == copyBtn);
        if(copyIdx >= 0){
            cells.insert(copyIdx + 1, moved);
            if(!relabelRows(cells, copyIdx + 1)){
                cells.remove(copyIdx + 1);
                cells.add(moved);
            }
        }else{
            cells.add(moved);
        }
        table.invalidateHierarchy();
        return true;
    }

    private static boolean relabelRows(Seq<Cell<?>> cells, int from){
        if(rowField == null || endRowField == null || from <= 0) return false;
        try{
            int row = rowField.getInt(cells.get(from - 1)) + 1;
            for(int i = from; i < cells.size; i++){
                Cell<?> c = cells.get(i);
                rowField.setInt(c, row);
                if(endRowField.getBoolean(c)) row++;
            }
            return true;
        }catch(Throwable t){
            return false;
        }
    }

    private static TextButton findButton(Element e, String text){
        if(e instanceof TextButton button && button.getLabel().textEquals(text)){
            return button;
        }
        if(e instanceof Group group){
            for(Element child : group.getChildren()){
                TextButton found = findButton(child, text);
                if(found != null) return found;
            }
        }
        return null;
    }

    private static void onCopy(LCanvas canvas, Element source){
        Element p = source;
        while(p != null && !(p instanceof Dialog)){
            p = p.parent;
        }
        if(p instanceof Dialog dialog) dialog.hide();

        try{
            Core.app.setClipboardText(buildLabeled(canvas));
        }catch(Throwable t){
            Log.err("[LogicAssist] Label copy failed", t);
        }
    }

    /** 将画布中的逻辑指令序列化为带标签（L<索引>:）的 mlog 文本。 */
    public static String buildLabeled(LCanvas canvas){
        Seq<Element> children = canvas.statements.getChildren();
        int size = children.size;

        LogicUtils.saveUIAll(canvas);

        IntSet targets = new IntSet();
        for(Element child : children){
            if(child instanceof StatementElem se && se.st instanceof JumpStatement jump
                && jump.destIndex >= 0 && jump.destIndex <= size){
                targets.add(jump.destIndex);
            }
        }

        StringBuilder out = new StringBuilder();
        StringBuilder sb = new StringBuilder();
        for(int i = 0; i < size; i++){
            if(targets.contains(i)){
                out.append('L').append(i).append(":\n");
            }

            if(!(children.get(i) instanceof StatementElem se)) continue;
            LStatement st = se.st;

            sb.setLength(0);
            if(st instanceof JumpStatement jump){
                writeJump(sb, jump, size);
            }else{
                st.write(sb);
            }
            if(!sb.isEmpty()) appendIndented(out, sb);
        }

        if(targets.contains(size)){
            out.append('L').append(size).append(":\n");
        }
        return out.toString();
    }

    private static void writeJump(StringBuilder sb, JumpStatement jump, int size){
        sb.append("jump ");
        if(jump.destIndex >= 0 && jump.destIndex <= size){
            sb.append('L').append(jump.destIndex);
        }else{
            sb.append(jump.destIndex);
        }
        sb.append(' ').append(jump.op.name())
          .append(' ').append(jump.value)
          .append(' ').append(jump.compare);
    }

    private static void appendIndented(StringBuilder out, StringBuilder sb){
        int start = 0;
        for(int i = 0; i <= sb.length(); i++){
            if(i == sb.length() || sb.charAt(i) == '\n'){
                out.append("    ").append(sb, start, i).append('\n');
                start = i + 1;
            }
        }
    }
}
