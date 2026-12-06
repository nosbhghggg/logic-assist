package logicassist;

import arc.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.input.*;
import arc.math.*;
import arc.math.geom.*;
import arc.scene.*;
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
import java.util.*;

/**
 * 积木框选与批量操作：支持框选积木、批量移动、批量复制、批量删除以及彩色滚动条交互。
 *
 * <p>通过场景捕获监听器拦截画布空白区与选中积木上的交互事件，接管选中积木的删除、新增与复制按钮。
 */
public class BoxSelect implements CanvasHook{

    private static final float MIN_DRAG_DIST = 8f;
    private static final float SCROLLBAR_WIDTH = 14f;
    private static final float SCROLLBAR_HIT_PADDING = 20f;
    private static final float AUTOSCROLL_MARGIN = 80f;
    private static final float AUTOSCROLL_SPEED = 15f;
    private static final float FILL_ALPHA = 0.15f;
    private static final float BORDER_ALPHA = 0.8f;
    private static final float GLOW_ALPHA = 0.18f;
    private static final float GLOW_WIDTH = 5f;
    private static final float BORDER_WIDTH = 1.5f;
    private static final float CORNER_LENGTH = 16f;
    private static final float CORNER_WIDTH = 2.5f;
    private static final float COPY_PREVIEW_ALPHA = 0.5f;
    private static final float SCROLLBAR_SEG_ALPHA = 0.35f;

    private static final Mat tmpMat = new Mat();
    private static final Mat tmpMat2 = new Mat();
    private static final Mat hookMat = new Mat();
    private static final Vec2 scrollbarTmp = new Vec2();
    private static final Color glowColor = new Color();
    private static final Color borderColor = new Color();

    private static final Field draggingField = LogicUtils.reflectField(LCanvas.class, "dragging");
    private static final Field selectingField = LogicUtils.reflectField(LCanvas.JumpButton.class, "selecting");
    private static final Field vScrollBoundsField = LogicUtils.reflectField(ScrollPane.class, "vScrollBounds");
    private static final Field vKnobBoundsField = LogicUtils.reflectField(ScrollPane.class, "vKnobBounds");
    private static final Field flingTimerField = LogicUtils.reflectField(ScrollPane.class, "flingTimer");

    private enum State{
        IDLE, SELECTING, SELECTED, DRAGGING_MOVE, DRAGGING_COPY
    }
    private static State state = State.IDLE;

    private enum DragMode{ MOVE, COPY }
    private static DragMode dragMode = DragMode.MOVE;

    // 框选起止坐标（Stage 坐标系，用于最小拖拽距离判定）
    private static float selStartX, selStartY, selCurX, selCurY;
    // 框选起止坐标（DragLayout 本地坐标系，用于积木碰撞检测与选框绘制）
    private static float selStartLocalX, selStartLocalY, selCurLocalX, selCurLocalY;
    private static boolean dragMoved = false;

    private static final LinkedHashSet<StatementElem> selected = new LinkedHashSet<>();

    private static float dragStartMouseX, dragStartMouseY;
    private static float dragStartLocalX, dragStartLocalY;
    private static int dragInsertPos = -1;

    // 拖动开始时记录的各积木原始 y 坐标
    private static float[] dragBaseYs = null;

    private static float indicatorX, indicatorY, indicatorW, indicatorH;

    // 拖拽复制预备数据
    private static List<LStatement> clipboardCopies = null;
    private static int clipboardSize = 0;
    private static int[] clipboardSelectedIndices = null;

    private static Element overlay;
    private static InputListener captureListener;

    // 拖动积木时的滚动条变粗状态（0=常规宽度，1=扩展宽度）
    private static float hoverJumpAnim = 0f;

    // 边缘自动滚动抑制状态（在 beforeAct 记录并在 afterAct 恢复）
    private boolean suppressEdgeScroll = false;
    private float savedScrollY = 0f;

    @Override
    public void beforeAct(LCanvas canvas, float delta){
        suppressEdgeScroll = shouldSuppressEdgeScroll();
        savedScrollY = suppressEdgeScroll ? canvas.pane.getScrollY() : 0f;
    }

    @Override
    public void afterAct(LCanvas canvas, float delta){
        if(suppressEdgeScroll){
            canvas.pane.setScrollYForce(savedScrollY);
            suppressEdgeScroll = false;
        }
    }

    @Override
    public void beforeDraw(LCanvas canvas){
        if(isDragging()){
            drawInsertIndicatorUnder();
        }
    }

    @Override
    public void afterDraw(LCanvas canvas){
        if(!isSelecting() && !isDragging()){
            Mat oldTrans = hookMat.set(Draw.trans());
            Draw.trans().idt();
            drawHighlights();
            if(isScrollbarEnabled()){
                drawColorScrollbar(canvas);
            }
            Draw.trans(oldTrans);
        }
    }

    public static boolean isScrollbarEnabled(){
        return JumpLineColor.isScrollbarColorEnabled();
    }

    public static boolean isScrollbarJumpEnabled(){
        return JumpLineColor.isScrollbarHoverJumpEnabled();
    }

    public static boolean isDragging(){
        return state == State.DRAGGING_MOVE || state == State.DRAGGING_COPY;
    }

    public static boolean isSelecting(){
        return state == State.SELECTING;
    }

    public static void init(){
        Core.app.post(() -> {
            LCanvas canvas = LogicUtils.getCanvas();
            if(canvas == null){
                Core.app.post(BoxSelect::init);
                return;
            }
            setup();
            Log.info("[LogicAssist] BoxSelect initialized.");

            LogicDialog dialog = Vars.ui.logic;
            if(dialog != null){
                dialog.hidden(() -> {
                    if(state != State.IDLE){
                        resetState(canvas);
                    }
                });
            }
        });

        Core.scene.addListener(new InputListener(){
            @Override
            public boolean keyDown(InputEvent event, KeyCode key){
                if(key != KeyCode.del && key != KeyCode.backspace) return false;
                LogicDialog dialog = Vars.ui.logic;
                if(dialog == null || !dialog.isShown()) return false;
                if(state != State.SELECTED || selected.isEmpty()) return false;
                LCanvas canvas = LogicUtils.getCanvas();
                if(canvas != null){
                    deleteSelected(canvas);
                    return true;
                }
                return false;
            }
        });
    }

    private static void setup(){
        if(captureListener == null){
            captureListener = new InputListener(){
                @Override
                public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                    return handleTouchDown(event, x, y, button);
                }

                @Override
                public void touchDragged(InputEvent event, float x, float y, int pointer){
                    handleTouchDragged(x, y);
                }

                @Override
                public void touchUp(InputEvent event, float x, float y, int pointer, KeyCode button){
                    handleTouchUp();
                }
            };
            Core.scene.addCaptureListener(captureListener);
        }

        overlay = new Element(){
            @Override
            public void draw(){
                drawOverlay();
            }
        };
        overlay.touchable = Touchable.disabled;
        overlay.cullable = false;
        overlay.visible = true;
        Core.scene.add(overlay);
        overlay.update(() -> {
            LogicDialog dialog = Vars.ui != null ? Vars.ui.logic : null;
            if(dialog == null || !dialog.isShown()){
                hoverJumpAnim = 0f;
                return;
            }

            overlay.setSize(Core.graphics.getWidth(), Core.graphics.getHeight());
            if(isSelecting() || isDragging()){
                overlay.toFront();
            }

            if(isDragging()){
                LCanvas c = LogicUtils.getCanvas();
                if(c != null){
                    float mx = Core.input.mouseX();
                    float my = Core.input.mouseY();
                    updateDrag(c, mx, my);
                    if(!(isScrollbarJumpEnabled() && c.pane != null && isScrollbarHit(c.pane, mx, my))){
                        autoScroll(c);
                    }
                }
            }else if(state == State.SELECTING){
                LCanvas c = LogicUtils.getCanvas();
                if(c != null){
                    float mx = Core.input.mouseX();
                    float my = Core.input.mouseY();
                    selCurX = mx;
                    selCurY = my;
                    Vec2 curLocal = c.statements.stageToLocalCoordinates(Tmp.v2.set(mx, my));
                    selCurLocalX = curLocal.x;
                    selCurLocalY = curLocal.y;
                    if(dragMoved){
                        updateSelection(c);
                    }
                    autoScroll(c);
                }
            }

            updateScrollbarHoverJump();
        });
    }

    private static boolean shouldIntercept(LCanvas canvas){
        LogicDialog dialog = Vars.ui.logic;
        return dialog != null && dialog.isShown() && canvas != null && canvas.statements != null;
    }

    private static boolean isDescendantOfCanvas(Element elem, LCanvas canvas){
        Element current = elem;
        while(current != null){
            if(current == canvas) return true;
            current = current.parent;
        }
        return false;
    }

    private static boolean isClickWithinButtonBounds(Element target, float stageX, float stageY){
        return hasButtonAtRecursive(LogicUtils.findStatementElem(target), stageX, stageY);
    }

    private static boolean hasButtonAtRecursive(Element elem, float stageX, float stageY){
        if(elem instanceof Button){
            Vec2 local = elem.stageToLocalCoordinates(Tmp.v2.set(stageX, stageY));
            if(local.x >= -2f && local.x <= elem.getWidth() + 2f &&
               local.y >= -2f && local.y <= elem.getHeight() + 2f){
                return true;
            }
        }
        if(elem instanceof Group group){
            Seq<Element> children = group.getChildren();
            for(int i = 0; i < children.size; i++){
                if(hasButtonAtRecursive(children.get(i), stageX, stageY)) return true;
            }
        }
        return false;
    }

    private static boolean handleTouchDown(InputEvent event, float x, float y, KeyCode button){
        LCanvas canvas = LogicUtils.getCanvas();
        if(canvas == null || !shouldIntercept(canvas)) return false;

        if(button != KeyCode.mouseLeft && button != KeyCode.mouseMiddle){
            return false;
        }

        Vec2 stageCoords = Tmp.v1.set(x, y);
        Element target = event.targetActor;

        if(!isDescendantOfCanvas(target, canvas)){
            return false;
        }

        if(target instanceof Image){
            return tryHijackButton(canvas, event, target);
        }

        Element btnCheck = target;
        while(btnCheck != null && !(btnCheck instanceof Button)) btnCheck = btnCheck.parent;
        if(btnCheck != null || isClickWithinButtonBounds(target, stageCoords.x, stageCoords.y)){
            return false;
        }

        if(canvas.pane != null && canvas.pane.hasScroll() && isScrollbarHit(canvas.pane, stageCoords.x, stageCoords.y)){
            if(isScrollbarEnabled()){
                boolean handled = handleScrollbarClick(canvas.pane, stageCoords.x, stageCoords.y);
                if(handled) event.stop();
                return handled;
            }
            return false;
        }

        StatementElem clickedStmt = LogicUtils.findStatementElem(target);
        boolean onStatement = clickedStmt != null;
        boolean onSelectedStatement = onStatement && selected.contains(clickedStmt);

        if(onStatement && !onSelectedStatement){
            if(Core.input.keyDown(KeyCode.controlLeft)){
                selected.clear();
                selected.add(clickedStmt);
                startDrag(canvas, stageCoords.x, stageCoords.y, button);
                event.stop();
                return true;
            }
            if(!selected.isEmpty()){
                clearSelection();
            }
            return false;
        }

        if(onSelectedStatement){
            startDrag(canvas, stageCoords.x, stageCoords.y, button);
            event.stop();
            return true;
        }

        startBoxSelect(canvas, stageCoords.x, stageCoords.y);
        event.stop();
        return true;
    }

    private static void handleTouchDragged(float x, float y){
        LCanvas canvas = LogicUtils.getCanvas();
        if(canvas == null || state == State.IDLE) return;

        if(state == State.SELECTING){
            selCurX = x;
            selCurY = y;
            Vec2 curLocal = canvas.statements.stageToLocalCoordinates(Tmp.v2.set(x, y));
            selCurLocalX = curLocal.x;
            selCurLocalY = curLocal.y;
            if(!dragMoved && (Math.abs(selCurX - selStartX) > MIN_DRAG_DIST || Math.abs(selCurY - selStartY) > MIN_DRAG_DIST)){
                dragMoved = true;
            }
        }else if(isDragging()){
            if(!dragMoved && (Math.abs(x - dragStartMouseX) > MIN_DRAG_DIST || Math.abs(y - dragStartMouseY) > MIN_DRAG_DIST)){
                dragMoved = true;
            }
        }
    }

    private static void handleTouchUp(){
        LCanvas canvas = LogicUtils.getCanvas();
        if(canvas == null) return;

        if(state == State.SELECTING){
            if(!dragMoved || selected.isEmpty()){
                if(!selected.isEmpty()) clearSelection();
                state = State.IDLE;
            }else{
                state = State.SELECTED;
                updateSelectedButtonIcons();
            }
        }else if(state == State.DRAGGING_MOVE){
            if(dragMoved && dragInsertPos >= 0){
                executeDragMove(canvas, dragInsertPos);
            }else{
                cancelDrag(canvas);
            }
        }else if(state == State.DRAGGING_COPY){
            if(dragMoved && dragInsertPos >= 0){
                executeDragCopy(canvas, dragInsertPos);
            }else{
                cancelDrag(canvas);
            }
        }
    }

    /** 拦截选中积木标题栏上的按钮（删除、+号、复制图标），将其转换为批量操作。 */
    private static boolean tryHijackButton(LCanvas canvas, InputEvent event, Element target){
        if(selected.isEmpty()) return false;

        Element btn = target.parent;
        while(btn != null && !(btn instanceof ImageButton)) btn = btn.parent;
        if(!(btn instanceof ImageButton button)) return false;

        StatementElem stmtElem = LogicUtils.findStatementElem(button);
        if(stmtElem == null || !selected.contains(stmtElem)) return false;

        Drawable icon = button.getStyle().imageUp;
        if(icon == Icon.cancel){
            event.stop();
            Core.app.post(() -> deleteSelected(canvas));
            return true;
        }
        if(icon == Icon.add){
            event.stop();
            Core.app.post(() -> duplicateSelectedBelow(canvas));
            return true;
        }
        if(icon == Icon.copy || icon == Icon.move){
            event.stop();
            dragMode = (dragMode == DragMode.MOVE) ? DragMode.COPY : DragMode.MOVE;
            updateSelectedButtonIcons();
            return true;
        }
        return false;
    }

    private static void updateSelectedButtonIcons(){
        Drawable modeIcon = (dragMode == DragMode.MOVE) ? Icon.move : Icon.copy;
        for(StatementElem elem : selected){
            findAndSetIcon(elem, Icon.copy, modeIcon);
            findAndSetIcon(elem, Icon.move, modeIcon);
        }
    }

    private static boolean findAndSetIcon(Element e, Drawable oldIcon, Drawable newIcon){
        if(e instanceof ImageButton btn && btn.getStyle().imageUp == oldIcon){
            ImageButton.ImageButtonStyle newStyle = new ImageButton.ImageButtonStyle(btn.getStyle());
            newStyle.imageUp = newIcon;
            btn.setStyle(newStyle);
            return true;
        }
        if(e instanceof Group group){
            for(Element child : group.getChildren()){
                if(findAndSetIcon(child, oldIcon, newIcon)) return true;
            }
        }
        return false;
    }

    private static void restoreButtonIcons(){
        for(StatementElem se : selected){
            findAndSetIcon(se, Icon.move, Icon.copy);
        }
    }

    private static void duplicateSelectedBelow(LCanvas canvas){
        clearDraggingField(canvas);

        List<StatementElem> sorted = getSortedSelected();
        if(sorted.isEmpty()) return;

        Seq<Element> children = canvas.statements.getChildren();
        int lastIdx = sorted.get(sorted.size() - 1).index;
        int insertPos = lastIdx + 1;

        int[] selectedIndices = new int[sorted.size()];
        Seq<LStatement> copies = new Seq<>();
        for(int i = 0; i < sorted.size(); i++){
            selectedIndices[i] = sorted.get(i).index;
            sorted.get(i).st.saveUI();
            LStatement copy = sorted.get(i).st.copy();
            if(copy != null) copies.add(copy);
        }

        if(copies.isEmpty() || children.size + copies.size > LExecutor.maxInstructions) return;

        adjustJumpDestIndices(copies, selectedIndices, insertPos, copies.size);
        insertAndLayoutCopies(canvas, copies, insertPos);
        restoreButtonIcons();
        reselectRange(canvas, insertPos, copies.size);
        state = State.SELECTED;
    }

    private static void insertAndLayoutCopies(LCanvas canvas, Seq<LStatement> copies, int insertPos){
        for(int i = 0; i < copies.size; i++){
            canvas.addAt(insertPos + i, copies.get(i));
        }
        for(LStatement st : copies){
            st.setupUI();
        }

        finalizeLayout(canvas);
        for(LStatement st : copies){
            if(st instanceof JumpStatement) st.setupUI();
        }
        LogicUtils.saveUIAll(canvas);
        canvas.statements.jumps.act(0f);
    }

    private static void startBoxSelect(LCanvas canvas, float mx, float my){
        selStartX = selCurX = mx;
        selStartY = selCurY = my;
        Vec2 startLocal = canvas.statements.stageToLocalCoordinates(Tmp.v2.set(mx, my));
        selStartLocalX = selCurLocalX = startLocal.x;
        selStartLocalY = selCurLocalY = startLocal.y;
        dragMoved = false;
        state = State.SELECTING;
    }

    private static void updateSelection(LCanvas canvas){
        selected.clear();
        float minX = Math.min(selStartLocalX, selCurLocalX);
        float minY = Math.min(selStartLocalY, selCurLocalY);
        float maxX = Math.max(selStartLocalX, selCurLocalX);
        float maxY = Math.max(selStartLocalY, selCurLocalY);

        for(Element child : canvas.statements.getChildren()){
            if(!(child instanceof StatementElem se)) continue;
            if(minX < child.x + child.getWidth() && maxX > child.x &&
               minY < child.y + child.getHeight() && maxY > child.y){
                selected.add(se);
            }
        }
    }

    private static void clearSelection(){
        restoreButtonIcons();
        selected.clear();
        state = State.IDLE;
    }

    /** 重置所有积木的 translation 偏移并恢复默认视口裁剪标记。 */
    private static void resetAllTranslations(LCanvas canvas){
        if(canvas == null || canvas.statements == null) return;
        for(Element child : canvas.statements.getChildren()){
            child.setTranslation(0, 0);
            child.cullable = true;
        }
    }

    /** 重置框选与拖拽状态，在对话框关闭或画布 rebuild 时调用。 */
    public static void resetState(LCanvas canvas){
        clearDraggingField(canvas);
        restoreButtonIcons();
        resetAllTranslations(canvas);
        selected.clear();
        state = State.IDLE;
        dragInsertPos = -1;
        dragMoved = false;
        dragBaseYs = null;
        clearClipboard();
    }

    private static void clearClipboard(){
        clipboardCopies = null;
        clipboardSize = 0;
        clipboardSelectedIndices = null;
    }

    private static void startDrag(LCanvas canvas, float mx, float my, KeyCode button){
        dragStartMouseX = mx;
        dragStartMouseY = my;
        Vec2 startLocal = canvas.statements.stageToLocalCoordinates(Tmp.v2.set(mx, my));
        dragStartLocalX = startLocal.x;
        dragStartLocalY = startLocal.y;
        dragInsertPos = -1;
        dragMoved = false;

        Seq<Element> children = canvas.statements.getChildren();
        dragBaseYs = new float[children.size];
        for(int i = 0; i < children.size; i++){
            dragBaseYs[i] = children.get(i).y;
        }

        boolean isCopy = Core.input.keyDown(KeyCode.controlLeft) || dragMode == DragMode.COPY || button == KeyCode.mouseMiddle;
        clearDraggingField(canvas);

        if(isCopy){
            prepareCopyData();
            state = State.DRAGGING_COPY;
        }else{
            state = State.DRAGGING_MOVE;
        }
    }

    /** 拖拽期间每帧通过 translation 更新积木视觉偏移与插入位置指示器，保持跳转线实时跟随。 */
    private static void updateDrag(LCanvas canvas, float mx, float my){
        clearDraggingField(canvas);

        Seq<Element> children = canvas.statements.getChildren();
        if(dragBaseYs != null && dragBaseYs.length == children.size){
            for(int i = 0; i < children.size; i++){
                children.get(i).y = dragBaseYs[i];
            }
        }

        LogicUtils.clearNeedsLayout(canvas.statements);
        for(int i = 0; i < children.size; i++){
            Element child = children.get(i);
            child.setTranslation(0, 0);
            // Arc Group.drawChildren 的裁剪判断检查的是偏移前的 child.y 而非 child.y + translation.y；
            // 拖动期间临时关闭 cullable，防止下方原本在视口外的积木通过 translation 上移进入视口时被误剔除隐身
            child.cullable = false;
        }

        if(state == State.DRAGGING_MOVE){
            relayoutNonSelected(canvas);
            Vec2 localMouse = canvas.statements.stageToLocalCoordinates(Tmp.v2.set(mx, my));
            float dx = localMouse.x - dragStartLocalX;
            float dy = localMouse.y - dragStartLocalY;
            for(StatementElem elem : selected){
                elem.setTranslation(dx, dy);
            }
        }

        dragInsertPos = computeInsertPosition(canvas, my);
        applyInsertShift(canvas);

        canvas.statements.jumps.act(0f);
        updateIndicatorGeometry(canvas);

        if(Core.input.keyTap(KeyCode.mouseRight) || Core.input.keyTap(KeyCode.escape)){
            cancelDrag(canvas);
        }
    }

    /** 判断指定元素在当前拖拽模式下是否跳过排版（移动模式跳过被拖动元素）。 */
    private static boolean isSkippedForLayout(Element child){
        return state != State.DRAGGING_COPY && child instanceof StatementElem && selected.contains(child);
    }

    private static int computeInsertPosition(LCanvas canvas, float stageY){
        Seq<Element> children = canvas.statements.getChildren();
        if(children.isEmpty()) return 0;

        float localY = canvas.statements.stageToLocalCoordinates(Tmp.v2.set(0, stageY)).y;
        int idx = 0;
        for(int i = 0; i < children.size; i++){
            Element child = children.get(i);
            if(isSkippedForLayout(child)) continue;
            float centerLocalY = child.y + child.translation.y + child.getHeight() / 2f;
            if(localY > centerLocalY) return idx;
            idx++;
        }
        return idx;
    }

    private static void relayoutNonSelected(LCanvas canvas){
        Seq<Element> children = canvas.statements.getChildren();
        float space = Scl.scl(10f);
        float totalHeight = canvas.statements.getHeight();
        float compactY = 0;

        for(int i = 0; i < children.size; i++){
            Element e = children.get(i);
            if(e instanceof StatementElem && selected.contains(e)) continue;
            float elemH = e.getHeight() > 0 ? e.getHeight() : e.getPrefHeight();
            float originalY = dragBaseYs != null && i < dragBaseYs.length ? dragBaseYs[i] : e.y;
            float newY = totalHeight - compactY - elemH;
            e.setTranslation(0, newY - originalY);
            compactY += elemH + space;
        }
    }

    private static float getSelectedTotalHeight(float space){
        if(selected.isEmpty()) return 0f;
        float total = -space;
        for(StatementElem elem : selected){
            total += elem.getHeight() + space;
        }
        return total;
    }

    private static void applyInsertShift(LCanvas canvas){
        if(dragInsertPos < 0 || selected.isEmpty()) return;

        float shiftAmount = getSelectedTotalHeight(Scl.scl(10f));
        if(shiftAmount <= 0) return;

        Seq<Element> children = canvas.statements.getChildren();
        int idx = 0;
        for(int i = 0; i < children.size; i++){
            Element child = children.get(i);
            if(isSkippedForLayout(child)) continue;
            if(idx >= dragInsertPos){
                child.setTranslation(child.translation.x, child.translation.y - shiftAmount);
            }
            idx++;
        }
    }

    private static void updateIndicatorGeometry(LCanvas canvas){
        if(dragInsertPos < 0) return;

        Seq<Element> children = canvas.statements.getChildren();
        float space = Scl.scl(10f);
        float totalH = getSelectedTotalHeight(space);

        Element before = null;
        Element last = null;
        int idx = 0;
        for(int i = 0; i < children.size; i++){
            Element child = children.get(i);
            if(isSkippedForLayout(child)) continue;
            if(idx == dragInsertPos - 1) before = child;
            last = child;
            idx++;
        }

        float insertLocalY;
        float drawLocalX = 0;
        if(idx == 0 || dragInsertPos == 0){
            insertLocalY = canvas.statements.getHeight();
        }else{
            Element ref = (before != null) ? before : last;
            insertLocalY = ref.y + ref.translation.y - space;
            drawLocalX = ref.x;
        }

        Vec2 stagePos = canvas.statements.localToStageCoordinates(Tmp.v1.set(drawLocalX, insertLocalY));
        indicatorX = stagePos.x;
        indicatorY = stagePos.y - totalH;
        indicatorW = canvas.statements.getWidth();
        indicatorH = totalH;
    }

    private static void autoScroll(LCanvas canvas){
        if(canvas.pane == null) return;
        float mouseY = Core.input.mouseY();
        float screenH = Core.graphics.getHeight();
        float margin = Scl.scl(AUTOSCROLL_MARGIN);
        float speed = Scl.scl(AUTOSCROLL_SPEED) * Time.delta;

        if(mouseY < margin){
            canvas.pane.setScrollY(canvas.pane.getScrollY() + speed);
        }else if(mouseY > screenH - margin){
            canvas.pane.setScrollY(canvas.pane.getScrollY() - speed);
        }
    }

    private static Rect getScrollRect(Field field, ScrollPane pane){
        if(field == null || pane == null) return null;
        try{
            return (Rect)field.get(pane);
        }catch(Exception e){
            return null;
        }
    }

    private static boolean isScrollbarHit(ScrollPane pane, float stageX, float stageY){
        Rect vScrollBounds = getScrollRect(vScrollBoundsField, pane);
        if(vScrollBounds != null && vScrollBounds.width > 0 && vScrollBounds.height > 0){
            Vec2 local = pane.stageToLocalCoordinates(scrollbarTmp.set(stageX, stageY));
            return local.x >= vScrollBounds.x - SCROLLBAR_HIT_PADDING &&
                   local.x <= vScrollBounds.x + vScrollBounds.width;
        }
        Vec2 paneStage = pane.localToStageCoordinates(scrollbarTmp.set(0, 0));
        return stageX > paneStage.x + pane.getWidth() - SCROLLBAR_WIDTH;
    }

    private static boolean handleScrollbarClick(ScrollPane pane, float stageX, float stageY){
        try{
            Rect vKnobBounds = getScrollRect(vKnobBoundsField, pane);
            Vec2 local = pane.stageToLocalCoordinates(Tmp.v1.set(stageX, stageY));

            if(vKnobBounds != null && vKnobBounds.width > 0 && vKnobBounds.height > 0 &&
               local.x >= vKnobBounds.x && local.x <= vKnobBounds.x + vKnobBounds.width &&
               local.y >= vKnobBounds.y && local.y <= vKnobBounds.y + vKnobBounds.height){
                return false;
            }

            if(pane.getMaxY() <= 0) return false;

            pane.cancel();
            scrollToStageY(pane, stageY);
            return true;
        }catch(Exception e){
            Log.err("[LogicAssist] handleScrollbarClick failed", e);
            return false;
        }
    }

    private static void scrollToStageY(ScrollPane pane, float stageY){
        try{
            Rect vScrollBounds = getScrollRect(vScrollBoundsField, pane);
            Rect vKnobBounds = getScrollRect(vKnobBoundsField, pane);
            Vec2 local = pane.stageToLocalCoordinates(Tmp.v1.set(0, stageY));

            float maxScroll = pane.getMaxY();
            if(maxScroll <= 0) return;

            float ratio;
            if(vScrollBounds != null && vScrollBounds.height > 0){
                float knobH = (vKnobBounds != null) ? vKnobBounds.height : 0;
                float trackHeight = vScrollBounds.height - knobH;
                if(trackHeight > 0){
                    ratio = (vScrollBounds.y + vScrollBounds.height - knobH / 2f - local.y) / trackHeight;
                }else{
                    ratio = (vScrollBounds.y + vScrollBounds.height - local.y) / vScrollBounds.height;
                }
            }else{
                ratio = 1f - (local.y / pane.getHeight());
            }

            pane.setScrollYForce(Mathf.clamp(ratio, 0f, 1f) * maxScroll);
            pane.setVelocityY(0);
            if(flingTimerField != null) flingTimerField.setFloat(pane, 0);
        }catch(Exception e){
            Log.warn("[LogicAssist] scrollToStageY failed", e);
        }
    }

    /** 鼠标按住且位于滚动条区域时，返回 true 以抑制原版 LCanvas.act() 的边缘自动滚动。 */
    public static boolean shouldSuppressEdgeScroll(){
        if(!isScrollbarEnabled() || !Core.input.isTouched()) return false;
        LCanvas canvas = LogicUtils.getCanvas();
        if(canvas == null || canvas.pane == null || !canvas.pane.hasScroll()) return false;
        return isScrollbarHit(canvas.pane, Core.input.mouseX(), Core.input.mouseY());
    }

    private static boolean isAnyDragging(LCanvas canvas){
        if(isDragging()) return true;
        try{
            if(draggingField != null && draggingField.get(canvas) != null) return true;
        }catch(Exception ignored){}
        return isJumpArrowDragging(canvas);
    }

    private static boolean isJumpArrowDragging(LCanvas canvas){
        if(selectingField == null || canvas == null || canvas.statements == null || canvas.statements.jumps == null){
            return false;
        }
        for(Element child : canvas.statements.jumps.getChildren()){
            if(child instanceof LCanvas.JumpCurve curve && curve.button != null){
                try{
                    if(selectingField.getBoolean(curve.button)) return true;
                }catch(Exception ignored){}
            }
        }
        return false;
    }

    /** 拖动积木或跳转箭头期间，当鼠标移至滚动条区域时直接跳转到对应滚动位置。 */
    public static void updateScrollbarHoverJump(){
        if(!isScrollbarEnabled() || !isScrollbarJumpEnabled()){
            hoverJumpAnim = 0f;
            return;
        }
        LCanvas canvas = LogicUtils.getCanvas();
        LogicDialog dialog = Vars.ui != null ? Vars.ui.logic : null;
        if(canvas == null || canvas.pane == null || !canvas.pane.hasScroll() || dialog == null || !dialog.isShown()){
            hoverJumpAnim = 0f;
            return;
        }

        boolean dragging = isAnyDragging(canvas);
        hoverJumpAnim = dragging ? 1f : 0f;
        if(!dragging) return;

        float mx = Core.input.mouseX();
        float my = Core.input.mouseY();
        if(isScrollbarHit(canvas.pane, mx, my)){
            scrollToStageY(canvas.pane, my);
        }
    }

    private static void drawOverlay(){
        LCanvas canvas = LogicUtils.getCanvas();
        LogicDialog dialog = Vars.ui != null ? Vars.ui.logic : null;
        if(canvas == null || canvas.statements == null || dialog == null || !dialog.isShown()) return;

        switch(state){
            case SELECTING -> {
                drawSelectionBox(canvas);
                drawHighlights();
            }
            case DRAGGING_MOVE -> redrawSelectedBlocksOnTop(canvas);
            case DRAGGING_COPY -> drawCopyPreview(canvas);
            default -> {}
        }

        if(isScrollbarEnabled() && (isSelecting() || isDragging())){
            drawColorScrollbar(canvas);
        }
    }

    private static Color getModeColor(){
        boolean isCopy = switch(state){
            case DRAGGING_MOVE -> false;
            case DRAGGING_COPY -> true;
            default -> Core.input.keyDown(KeyCode.controlLeft) || dragMode == DragMode.COPY;
        };
        return isCopy ? Pal.heal : Pal.place;
    }

    private static void drawSelectionBox(LCanvas canvas){
        Vec2 startStage = canvas.statements.localToStageCoordinates(Tmp.v1.set(selStartLocalX, selStartLocalY));
        Vec2 curStage = canvas.statements.localToStageCoordinates(Tmp.v2.set(selCurLocalX, selCurLocalY));

        float minX = Math.min(startStage.x, curStage.x);
        float minY = Math.min(startStage.y, curStage.y);
        float maxX = Math.max(startStage.x, curStage.x);
        float maxY = Math.max(startStage.y, curStage.y);

        drawFillAndBorder(minX, minY, maxX - minX, maxY - minY);
    }

    private static void drawFillAndBorder(float x, float y, float w, float h){
        Color modeColor = getModeColor();

        Draw.color(modeColor, FILL_ALPHA);
        Fill.crect(x, y, w, h);

        glowColor.set(modeColor).a(GLOW_ALPHA);
        Lines.stroke(Scl.scl(GLOW_WIDTH), glowColor);
        Lines.rect(x, y, w, h);

        borderColor.set(modeColor).a(BORDER_ALPHA);
        Lines.stroke(Scl.scl(BORDER_WIDTH), borderColor);
        Lines.rect(x, y, w, h);

        drawCornerBrackets(x, y, w, h, modeColor);
        drawSelectionCount(x, y, h, modeColor);
        Draw.reset();
    }

    private static void drawCornerBrackets(float x, float y, float w, float h, Color color){
        float len = Math.min(Scl.scl(CORNER_LENGTH), Math.min(w, h) * 0.45f);
        if(len <= 0.5f) return;

        Lines.stroke(Scl.scl(CORNER_WIDTH), color);

        Lines.line(x, y, x + len, y);
        Lines.line(x, y, x, y + len);

        Lines.line(x + w - len, y, x + w, y);
        Lines.line(x + w, y, x + w, y + len);

        Lines.line(x, y + h - len, x, y + h);
        Lines.line(x, y + h, x + len, y + h);

        Lines.line(x + w - len, y + h, x + w, y + h);
        Lines.line(x + w, y + h - len, x + w, y + h);
    }

    private static void drawSelectionCount(float x, float y, float h, Color color){
        int count = selected.size();
        if(count <= 0) return;

        Fonts.outline.draw(Integer.toString(count), x + Scl.scl(4f), y + h - Scl.scl(4f),
            color, Scl.scl(0.9f), false, Align.left);
    }

    public static void drawHighlights(){
        if(selected.isEmpty()) return;

        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        for(StatementElem elem : selected){
            Vec2 v = elem.localToStageCoordinates(Tmp.v1.set(0, 0));
            minX = Math.min(minX, v.x);
            minY = Math.min(minY, v.y);
            maxX = Math.max(maxX, v.x + elem.getWidth());
            maxY = Math.max(maxY, v.y + elem.getHeight());
        }

        float pad = Scl.scl(4f);
        drawFillAndBorder(minX - pad, minY - pad, maxX - minX + pad * 2f, maxY - minY + pad * 2f);
    }

    /** 在垂直滚动条轨道上按各积木高度比例绘制对应类别的颜色分段。 */
    public static void drawColorScrollbar(LCanvas canvas){
        ScrollPane pane = canvas.pane;
        if(pane == null || !pane.hasScroll()) return;

        Rect vScrollBounds = getScrollRect(vScrollBoundsField, pane);
        if(vScrollBounds == null || vScrollBounds.width <= 0 || vScrollBounds.height <= 0) return;

        Vec2 bl = pane.localToStageCoordinates(Tmp.v1.set(vScrollBounds.x, vScrollBounds.y));
        float scrollbarX = bl.x;
        float scrollbarBottom = bl.y;
        float scrollbarW = vScrollBounds.width;
        float scrollbarH = vScrollBounds.height;
        float scrollbarTop = scrollbarBottom + scrollbarH;

        float expand = scrollbarW * (JumpLineColor.getHoverExpandRatio() - 1f) * hoverJumpAnim;
        float drawX = scrollbarX - expand;
        float drawW = scrollbarW + expand;

        Seq<Element> children = canvas.statements.getChildren();
        if(children.isEmpty()) return;

        float space = Scl.scl(10f);
        // 直接使用 DragLayout 布局后的总高度，避免每帧对全体积木执行第一遍高度求和遍历
        float totalHeight = canvas.statements.getHeight() - space;
        if(totalHeight <= 0 || totalHeight <= pane.getHeight()) return;

        float segAlpha = SCROLLBAR_SEG_ALPHA + 0.25f * hoverJumpAnim;
        float cy = 0;

        for(int i = 0; i < children.size; i++){
            Element child = children.get(i);
            // 直接读取已布局的 height 字段，避免每帧触发 Table.getPrefHeight() 计算
            float elemH = child.getHeight() > 0 ? child.getHeight() : child.getPrefHeight();
            float elemColorH = (elemH + space) / totalHeight * scrollbarH;
            float elemTop = scrollbarTop - (cy / totalHeight) * scrollbarH;

            Color c = Color.white;
            if(child instanceof StatementElem se && se.st != null){
                LCategory cat = se.st.category();
                if(cat != null && cat.color != null) c = cat.color;
            }

            float segTop = Math.min(scrollbarTop, elemTop);
            float segBottom = Math.max(scrollbarBottom, elemTop - elemColorH);
            if(segTop > segBottom){
                Draw.color(c, segAlpha);
                Fill.crect(drawX, segBottom, drawW, segTop - segBottom);
            }

            cy += elemH + space;
        }

        if(hoverJumpAnim > 0){
            Rect vKnobBounds = getScrollRect(vKnobBoundsField, pane);
            if(vKnobBounds != null && vKnobBounds.height > 0){
                Vec2 knobBl = pane.localToStageCoordinates(Tmp.v2.set(vKnobBounds.x, vKnobBounds.y));
                Draw.color(Color.lightGray, 0.85f * hoverJumpAnim);
                Fill.crect(drawX, knobBl.y, drawW, vKnobBounds.height);
            }
        }

        Draw.reset();
    }

    public static void drawInsertIndicatorUnder(){
        if(dragInsertPos < 0) return;
        Mat oldTrans = tmpMat.set(Draw.trans());
        Draw.trans(tmpMat2.idt());
        Draw.reset();
        Tex.pane.draw(indicatorX, indicatorY, indicatorW, indicatorH);
        Draw.reset();
        Draw.trans(oldTrans);
    }

    private static void redrawSelectedBlocksOnTop(LCanvas canvas){
        if(selected.isEmpty()) return;
        StatementElem first = selected.iterator().next();
        drawElementsWithOffset(canvas, first.translation.x, first.translation.y, 1f);
    }

    private static void drawCopyPreview(LCanvas canvas){
        if(selected.isEmpty()) return;
        Vec2 stageMouse = Core.scene.screenToStageCoordinates(Tmp.v1.set(Core.input.mouseX(), Core.input.mouseY()));
        Vec2 localMouse = canvas.statements.stageToLocalCoordinates(Tmp.v2.set(stageMouse));
        drawElementsWithOffset(canvas, localMouse.x - dragStartLocalX, localMouse.y - dragStartLocalY, COPY_PREVIEW_ALPHA);
    }

    private static void drawElementsWithOffset(LCanvas canvas, float dx, float dy, float alpha){
        if(selected.isEmpty()) return;

        Mat oldTrans = tmpMat.set(Draw.trans());
        Vec2 origin = canvas.statements.localToStageCoordinates(Tmp.v1.set(0, 0));
        tmpMat2.idt().setToTranslation(origin.x, origin.y);
        Draw.trans(tmpMat2);

        float screenH = Core.graphics.getHeight();

        Draw.reset();
        Draw.alpha(alpha);
        for(StatementElem elem : selected){
            // 视口裁剪：跳过偏移后完全位于屏幕可视区域之外的积木，避免大量选中积木在屏幕外重复渲染
            float stageY = origin.y + elem.y + dy;
            if(stageY + elem.getHeight() < 0f || stageY > screenH) continue;

            boolean oldCullable = elem.cullable;
            elem.cullable = false;
            elem.x += dx;
            elem.y += dy;
            try{
                elem.draw();
            }finally{
                elem.x -= dx;
                elem.y -= dy;
                elem.cullable = oldCullable;
            }
        }
        Draw.reset();
        Draw.trans(oldTrans);
    }

    private static void executeDragMove(LCanvas canvas, int insertPos){
        clearDraggingField(canvas);
        resetAllTranslations(canvas);
        dragBaseYs = null;

        List<StatementElem> sorted = getSortedSelected();
        Seq<Element> children = canvas.statements.getChildren();
        int count = sorted.size();

        for(StatementElem elem : sorted){
            elem.remove();
        }

        int actualInsert = Math.max(0, Math.min(insertPos, children.size));
        for(int i = 0; i < count; i++){
            canvas.statements.addChildAt(actualInsert + i, sorted.get(i));
        }

        finalizeLayout(canvas);
        LogicUtils.saveUIAll(canvas);
        canvas.statements.jumps.act(0f);
        reselectRange(canvas, actualInsert, count);
        state = State.SELECTED;
    }

    private static void prepareCopyData(){
        List<StatementElem> sorted = getSortedSelected();

        clipboardSelectedIndices = new int[sorted.size()];
        clipboardCopies = new ArrayList<>(sorted.size());
        for(int i = 0; i < sorted.size(); i++){
            StatementElem elem = sorted.get(i);
            clipboardSelectedIndices[i] = elem.index;
            elem.st.saveUI();
            LStatement copy = elem.st.copy();
            if(copy != null) clipboardCopies.add(copy);
        }
        clipboardSize = clipboardCopies.size();
    }

    private static void executeDragCopy(LCanvas canvas, int insertPos){
        clearDraggingField(canvas);
        resetAllTranslations(canvas);
        dragBaseYs = null;

        if(clipboardCopies == null || clipboardCopies.isEmpty() ||
           canvas.statements.getChildren().size + clipboardSize > LExecutor.maxInstructions){
            state = State.SELECTED;
            return;
        }

        Seq<LStatement> copies = new Seq<>(clipboardCopies.size());
        for(LStatement st : clipboardCopies){
            LStatement copy = st.copy();
            if(copy != null) copies.add(copy);
        }
        if(copies.isEmpty()){
            state = State.SELECTED;
            return;
        }

        int actualInsert = Math.max(0, Math.min(insertPos, canvas.statements.getChildren().size));
        adjustJumpDestIndices(copies, clipboardSelectedIndices, actualInsert, copies.size);

        insertAndLayoutCopies(canvas, copies, actualInsert);
        reselectRange(canvas, actualInsert, copies.size);

        clearClipboard();
        state = State.SELECTED;
    }

    private static void cancelDrag(LCanvas canvas){
        clearDraggingField(canvas);
        resetAllTranslations(canvas);
        dragBaseYs = null;
        clearClipboard();
        dragInsertPos = -1;
        state = State.SELECTED;
    }

    private static void deleteSelected(LCanvas canvas){
        clearDraggingField(canvas);
        resetAllTranslations(canvas);

        for(StatementElem elem : getSortedSelected()){
            elem.remove();
        }

        LogicUtils.saveUIAll(canvas);
        finalizeLayout(canvas);

        selected.clear();
        state = State.IDLE;
    }

    private static List<StatementElem> getSortedSelected(){
        List<StatementElem> sorted = new ArrayList<>(selected);
        // Android 端 classes.dex 未包含 Comparator$-CC，改用原地插入排序
        for(int i = 1; i < sorted.size(); i++){
            StatementElem current = sorted.get(i);
            int j = i - 1;
            while(j >= 0 && sorted.get(j).index > current.index){
                sorted.set(j + 1, sorted.get(j));
                j--;
            }
            sorted.set(j + 1, current);
        }
        return sorted;
    }

    private static void adjustJumpDestIndices(Seq<LStatement> copies, int[] selectedIndices, int insertPos, int copySize){
        for(LStatement st : copies){
            if(st instanceof JumpStatement js && js.destIndex != -1){
                int oldDest = js.destIndex;
                int selectedPos = -1;
                if(selectedIndices != null){
                    for(int i = 0; i < selectedIndices.length; i++){
                        if(selectedIndices[i] == oldDest){
                            selectedPos = i;
                            break;
                        }
                    }
                }
                if(selectedPos >= 0){
                    js.destIndex = insertPos + selectedPos;
                }else if(oldDest >= insertPos){
                    js.destIndex = oldDest + copySize;
                }
            }
        }
    }

    private static void reselectRange(LCanvas canvas, int start, int count){
        selected.clear();
        Seq<Element> newChildren = canvas.statements.getChildren();
        for(int i = start; i < start + count && i < newChildren.size; i++){
            if(newChildren.get(i) instanceof StatementElem se){
                selected.add(se);
            }
        }
        updateSelectedButtonIcons();
    }

    private static void finalizeLayout(LCanvas canvas){
        canvas.statements.updateJumpHeights = true;
        canvas.statements.invalidate();
        canvas.statements.validate();
        canvas.statements.invalidate();
        canvas.statements.validate();
        canvas.statements.jumps.act(0f);
    }

    private static void clearDraggingField(LCanvas canvas){
        if(draggingField == null || canvas == null) return;
        try{
            draggingField.set(canvas, null);
        }catch(Exception ignored){}
    }
}
