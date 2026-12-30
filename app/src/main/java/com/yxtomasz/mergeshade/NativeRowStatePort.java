package com.yxtomasz.mergeshade;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.util.AttributeSet;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.WeakHashMap;

/** Access the real row/adapter without retaining or moving its View. */
final class NativeRowStatePort {
    private static boolean loggedPreview;
    private static boolean loggedNativePreview;
    private static final Map<View, Object> singleLineModels = new WeakHashMap<>();
    private final WeakReference<Object> entry;
    private final boolean bundle;
    private String lastBackgroundState;
    private boolean loggedLocalChildBackground;

    NativeRowStatePort(Object entry, boolean bundle) {
        this.entry = new WeakReference<>(entry);
        this.bundle = bundle;
    }

    private Object row() throws ReflectiveOperationException {
        Object source = entry.get();
        if (source == null) return null;
        if (bundle) return field(source, "row");
        Object controller = field(source, "mRowController");
        return controller == null ? null : call(controller, "getView");
    }

    Object rowObject() {
        try {
            return row();
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    boolean matchesController(Object controller) throws ReflectiveOperationException {
        Object nativeRow = row();
        return nativeRow != null && controller != null
                && call(controller, "getView") == nativeRow;
    }

    Boolean isGroupExpanded() {
        try {
            Object row = row();
            return row == null ? null : (Boolean) call(row, "isGroupExpanded");
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    /** Read the original material interactor's current type without writing it. */
    Boolean isGlassMaterial() {
        try {
            Object row = row();
            if (row == null) return null;
            Object injector = call(row, "getInjector");
            if (injector == null) return null;
            Object interactor = field(injector, "notificationMaterialStateInteractor");
            if (interactor == null) return null;
            Object type = field(interactor, "materialType");
            return type != null && "GLASS".equals(type.toString());
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    /**
     * Native material identity used by the row presentation diff. Unlike the
     * boolean above this must distinguish BLUR and NON so a mode switch that
     * leaves both non-glass still re-binds the native background.
     */
    String materialStateKey() {
        try {
            Object row = row();
            if (row == null) return "no-row";
            Object injector = call(row, "getInjector");
            if (injector == null) return "no-injector";
            Object interactor = field(injector, "notificationMaterialStateInteractor");
            if (interactor == null) return "no-material";
            Object type = field(interactor, "materialType");
            return type == null ? "null" : type.toString();
        } catch (ReflectiveOperationException | RuntimeException e) {
            return "unavailable";
        }
    }

    private static boolean loggedGroupLayout;

    /** The real container's initialized dimension/state boundary; no original View retained. */
    static final class GroupLayout {
        final int childPadding, dividerHeight, collapsedHeaderMargin, expandedHeaderMargin;
        final int collapsedBottomPadding, headerRegion, visibleLimit;
        final int currentHeaderTranslation;
        final float dividerAlpha;
        final boolean miuiStyle, lowPriority, showDividersWhenExpanded;
        final String headerText;

        GroupLayout(int padding, int divider, int collapsedMargin, int expandedMargin,
                    int bottom, int headerRegion, int limit, boolean miuiStyle,
                    boolean lowPriority, String headerText, int currentHeaderTranslation,
                    float dividerAlpha, boolean showDividersWhenExpanded) {
            this.childPadding = padding;
            this.dividerHeight = divider;
            this.collapsedHeaderMargin = collapsedMargin;
            this.expandedHeaderMargin = expandedMargin;
            this.collapsedBottomPadding = bottom;
            this.headerRegion = headerRegion;
            this.visibleLimit = limit;
            this.miuiStyle = miuiStyle;
            this.lowPriority = lowPriority;
            this.headerText = headerText;
            this.currentHeaderTranslation = currentHeaderTranslation;
            this.dividerAlpha = dividerAlpha;
            this.showDividersWhenExpanded = showDividersWhenExpanded;
        }
    }

    GroupLayout groupLayout(boolean expanded) {
        try {
            Object row = row();
            if (row == null) return null;
            Object container = call(row, "getChildrenContainer");
            if (container == null) return null;
            Object injector = field(container, "mInjector");
            if (injector == null) return null;
            boolean nativeExpanded = (Boolean) field(container, "mChildrenExpanded");
            boolean stable = nativeExpanded == expanded
                    && !Boolean.TRUE.equals(field(container, "mIsUserSwipingToExpandRow"))
                    && !Boolean.TRUE.equals(call(row, "isGroupExpansionChanging"));
            int limit = stable ? (Integer) call(container, "getMaxAllowedVisibleChildren") : -1;
            // This host never expands an individual notification row, so
            // row.isExpanded() is always false here. Native showingAsLowPriority()
            // therefore reduces to mIsMinimized, even while the local group
            // transition makes the native container's stable flag false.
            boolean lowPriority = Boolean.TRUE.equals(field(container, "mIsMinimized"));
            Class<?> settings = Class.forName("com.miui.systemui.notification.NotificationSettingsHelper",
                    false, row.getClass().getClassLoader());
            boolean miui = Boolean.TRUE.equals(settings.getMethod("showMiuiStyle").invoke(null));
            Object info = field(injector, "mGroupInfo");
            CharSequence infoText = info instanceof TextView ? ((TextView) info).getText() : null;
            int header = 0;
            Object headerView = field(injector, "mMiuiGroupHeader");
            if (bundle) headerView = field(container, "mBundleHeaderView");
            if (headerView instanceof View && stable) {
                header = bundle ? ((View) headerView).getMeasuredHeight()
                        : expanded && miui ? (Integer) call(injector, "getGroupHeaderHeight") : 0;
            }
            GroupLayout layout = new GroupLayout(intField(container, "mChildPadding"),
                    intField(container, "mDividerHeight"),
                    bundle ? 0 : intField(container, "mCollapsedHeaderMargin"),
                    intField(container, "mAdditionalExpandedHeaderMargin"),
                    Math.max(0, ((Number) field(container, "mCollapsedBottomPadding")).intValue()),
                    Math.max(0, header), Math.max(-1, limit), miui, lowPriority,
                    infoText == null ? "" : infoText.toString(),
                    intField(container, "mCurrentHeaderTranslation"),
                    ((Number) field(container, "mDividerAlpha")).floatValue(),
                    Boolean.TRUE.equals(field(container, "mShowDividersWhenExpanded")));
            if (!loggedGroupLayout) {
                loggedGroupLayout = true;
                Log.i(MergeShadeModule.TAG, "native group layout active: divider=" + layout.dividerHeight
                        + " padding=" + layout.childPadding + " limit=" + layout.visibleLimit
                        + " showDividers=" + layout.showDividersWhenExpanded);
            }
            return layout;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    private static int intField(Object target, String name) throws ReflectiveOperationException {
        return Math.max(0, ((Number) field(target, name)).intValue());
    }

    static final class Preview {
        final String title;
        final String text;
        final int height;
        Preview(String title, String text, int height) {
            this.title = title;
            this.text = text;
            this.height = height;
        }
    }

    /**
     * The real SingleLineViewBinder's latest model for a native HybridNotificationView.
     * It is keyed weakly by the existing view so the module can rebuild the same native
     * content in its own row without taking ownership of the native row's View.
     */
    static void rememberSingleLineModel(Object view, Object model) {
        if (!(view instanceof View) || model == null) return;
        synchronized (singleLineModels) {
            singleLineModels.put((View) view, model);
        }
    }

    private View showingSingleLineView() throws ReflectiveOperationException {
        Object row = row();
        if (row == null) return null;
        Object layout = call(row, "getShowingLayout");
        if (layout == null) return null;
        Object single = call(layout, "getSingleLineView");
        return single instanceof View ? (View) single : null;
    }

    /** The native model bound to the currently shown private/public single-line view. */
    Object singleLineModel() {
        try {
            View single = showingSingleLineView();
            if (single == null) return null;
            synchronized (singleLineModels) {
                return singleLineModels.get(single);
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    /**
     * Inflate an independent view with the native payload layout and let the native
     * SingleLineViewBinder populate it from the model it already received. The native
     * HybridNotificationView remains attached to the original row and is never moved.
     */
    View createNativeSingleLinePreview(Object model) {
        if (model == null) return null;
        try {
            View nativeSingle = showingSingleLineView();
            if (nativeSingle == null) return null;
            String nativeName = nativeSingle.getClass().getSimpleName();
            String layoutName;
            if ("HybridConversationNotificationView".equals(nativeName)) {
                layoutName = "notification_2025_hybrid_conversation";
            } else if ("HybridMetricNotificationView".equals(nativeName)) {
                layoutName = "notification_2025_hybrid_metric";
            } else {
                layoutName = "notification_2025_hybrid";
            }
            int layoutId = nativeSingle.getContext().getResources()
                    .getIdentifier(layoutName, "layout", "com.android.systemui");
            if (layoutId == 0) return null;
            LayoutInflater inflater = LayoutInflater.from(nativeSingle.getContext());
            View preview = inflater.inflate(layoutId, null);
            ClassLoader loader = model.getClass().getClassLoader();
            Class<?> binder = Class.forName(
                    "com.android.systemui.statusbar.notification.row.ui.viewbinder.SingleLineViewBinder",
                    false, loader);
            Class<?> hybrid = Class.forName(
                    "com.android.systemui.statusbar.notification.row.HybridNotificationView",
                    false, loader);
            binder.getMethod("bind", model.getClass(), hybrid).invoke(null, model, preview);
            if (!loggedNativePreview) {
                loggedNativePreview = true;
                Log.i(MergeShadeModule.TAG, "native single-line view active: "
                        + preview.getClass().getSimpleName());
            }
            return preview;
        } catch (ReflectiveOperationException | RuntimeException e) {
            if (!loggedNativePreview) {
                loggedNativePreview = true;
                Log.w(MergeShadeModule.TAG, "native single-line view unavailable", e);
            }
            return null;
        }
    }

    private View backgroundView() throws ReflectiveOperationException {
        Object row = row();
        if (row == null) return null;
        Object value = field(row, "mBackgroundNormal");
        return value instanceof View ? (View) value : null;
    }

    /** Emit a diagnostics line only when the native background state changes. */
    void logBackgroundState() {
        try {
            View source = backgroundView();
            Object rowObject = row();
            if (source == null || rowObject == null) return;
            String state = "visibility=" + source.getVisibility()
                    + " alpha=" + source.getAlpha()
                    + " tint=" + field(source, "mTintColor")
                    + " normal=" + field(rowObject, "mNormalColor")
                    + " showNoBackground=" + field(rowObject, "mShowNoBackground")
                    + " summary=" + field(rowObject, "mIsSummaryWithChildren");
            if (state.equals(lastBackgroundState)) return;
            lastBackgroundState = state;
            Log.i(MergeShadeModule.TAG, "native row background state: " + state);
        } catch (ReflectiveOperationException | RuntimeException ignored) { }
    }

    /**
     * Inflate the same NotificationGroupHeader layout used by the MIUI injector.
     * The caller binds its group_info text and the collapse click to this host's
     * native-backed group expansion request.
     */
    View createNativeGroupHeader() {
        try {
            Object rowObject = row();
            if (rowObject == null) return null;
            Context context = null;
            Object container = call(rowObject, "getChildrenContainer");
            if (container != null) {
                Object injector = field(container, "mInjector");
                if (injector != null) {
                    Object sourceHeader = field(injector, "mMiuiGroupHeader");
                    if (sourceHeader instanceof View) context = ((View) sourceHeader).getContext();
                }
            }
            if (context == null && rowObject instanceof View) context = ((View) rowObject).getContext();
            if (context == null) return null;
            int layoutId = context.getResources().getIdentifier(
                    "notification_group_header", "layout", "com.android.systemui");
            if (layoutId == 0) layoutId = 0x7f0e035b;
            return LayoutInflater.from(context).inflate(layoutId, null);
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w(MergeShadeModule.TAG, "native group header unavailable", e);
            return null;
        }
    }

    /** A fresh divider inflated by the real group container (never detached from native). */
    View createNativeGroupDivider() {
        try {
            Object rowObject = row();
            if (rowObject == null) return null;
            Object container = call(rowObject, "getChildrenContainer");
            if (container == null) return null;
            Object result = container.getClass().getMethod("inflateDivider").invoke(container);
            return result instanceof View ? (View) result : null;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    /**
     * Local copy of NotificationChildrenContainerInjectorImpl.mAppIcon.
     * The native source view belongs to the original group and must not be
     * moved. The icon drawable was already resolved by NotifImageUtil.
     */
    View createNativeGroupAppIcon() {
        try {
            Object rowObject = row();
            if (rowObject == null) return null;
            Object container = call(rowObject, "getChildrenContainer");
            if (container == null) return null;
            Object injector = field(container, "mInjector");
            Object sourceView = field(injector, "mAppIcon");
            if (!(sourceView instanceof ImageView)) return null;
            ImageView source = (ImageView) sourceView;
            Drawable drawable = source.getDrawable();
            if (drawable == null) return null;
            Context context = source.getContext();
            ImageView copy = new ImageView(context);
            copy.setScaleType(source.getScaleType());
            Drawable constant = drawable.getConstantState() == null
                    ? drawable : drawable.getConstantState()
                    .newDrawable(source.getResources()).mutate();
            copy.setImageDrawable(constant);
            copy.setImageAlpha(source.getImageAlpha());
            copy.setColorFilter(source.getColorFilter());
            if (android.os.Build.VERSION.SDK_INT >= 21) {
                copy.setImageTintList(source.getImageTintList());
            }
            Drawable bg = source.getBackground();
            if (bg != null && bg.getConstantState() != null) {
                copy.setBackground(bg.getConstantState().newDrawable(source.getResources()).mutate());
            }
            copy.setPadding(source.getPaddingLeft(), source.getPaddingTop(),
                    source.getPaddingRight(), source.getPaddingBottom());
            copy.setClipToOutline(source.getClipToOutline());
            copy.setContentDescription(source.getContentDescription());
            copy.setVisibility(View.VISIBLE);
            return copy;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    /**
     * Bind the inflated header through the same two native view binders as
     * NotificationChildrenContainerInjectorImpl.updateMiuiHeader(). The real
     * row and material-state interactor remain SystemUI's own objects; only
     * the view tree is the independent copy owned by this host.
     */
    void bindNativeGroupHeaderBinders(View header) {
        if (header == null) return;
        try {
            Object rowObject = row();
            if (rowObject == null) return;
            Object container = call(rowObject, "getChildrenContainer");
            if (container == null) return;
            Object injector = field(container, "mInjector");
            Object interactor = injector == null ? null
                    : field(injector, "notificationMaterialStateInteractor");
            if (interactor == null) return;
            ClassLoader loader = rowObject.getClass().getClassLoader();
            int buttonId = header.getResources().getIdentifier(
                    "collapse_button", "id", "com.android.systemui");
            if (buttonId == 0) buttonId = 0x7f0b0291;
            int infoId = header.getResources().getIdentifier(
                    "group_info", "id", "com.android.systemui");
            if (infoId == 0) infoId = 0x7f0b04f0;
            View button = header.findViewById(buttonId);
            View info = header.findViewById(infoId);
            if (button != null) {
                invokeHeaderBinder(
                        "com.android.systemui.statusbar.notification.style.view.GroupCollapseButtonViewBinder",
                        loader, button, rowObject, interactor);
            }
            if (info != null) {
                invokeHeaderBinder(
                        "com.android.systemui.statusbar.notification.style.view.GroupHeaderTextViewBinder",
                        loader, info, rowObject, interactor);
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w(MergeShadeModule.TAG, "native group header binder unavailable", e);
        }
    }

    private static void invokeHeaderBinder(String name, ClassLoader loader, View view,
                                           Object row, Object interactor) throws ReflectiveOperationException {
        Class<?> binder = Class.forName(name, false, loader);
        for (Method method : binder.getMethods()) {
            if (!"bind".equals(method.getName()) || method.getParameterCount() != 3) continue;
            method.invoke(null, view, row, interactor);
            return;
        }
        throw new NoSuchMethodException(name + ".bind/3");
    }

    /**
     * Some rows obtained from the pipeline still carry the fully drawn background,
     * while the summary row's current mBackground has already been set to zero
     * (the native row is not the visible renderer in this host). Rebuild the same
     * native background through ActivatableNotificationView's initialization path
     * and tint it with the row's own calculated background color.
     */
    View wrapGroupWithInitializedBackground(View content) {
        try {
            View source = backgroundView();
            Object rowObject = row();
            if (source == null || rowObject == null) return null;
            Context context = source.getContext();
            Class<?> type = source.getClass();
            View background = (View) type.getConstructor(Context.class, AttributeSet.class)
                    .newInstance(context, null);
            boolean blur = false;
            try {
                Class<?> util = Class.forName("com.miui.systemui.notification.MiuiBaseNotifUtil",
                        false, type.getClassLoader());
                blur = Boolean.TRUE.equals(util.getMethod("isBackgroundBlurOpened", Context.class)
                        .invoke(null, context));
            } catch (ReflectiveOperationException | RuntimeException ignored) { }
            String resourceName = blur
                    ? "notification_heads_up_transparent_bg" : "notification_material_bg";
            int resourceId = context.getResources().getIdentifier(
                    resourceName, "drawable", "com.android.systemui");
            if (resourceId == 0) resourceId = blur ? 0x7f08184c : 0x7f08184f;
            type.getMethod("setCustomBackground", int.class).invoke(background, resourceId);
            syncNativeBackgroundView(background, source);
            Drawable drawable = (Drawable) field(background, "mBackground");
            Log.i(MergeShadeModule.TAG, "native group background initialized: resource="
                    + resourceName + " blur=" + blur + " color=#"
                    + Integer.toHexString(((Number) field(source, "mTintColor")).intValue())
                    + " drawable="
                    + (drawable == null ? "null" : drawable.getClass().getSimpleName())
                    + " sourceVisible=" + source.getVisibility()
                    + " drawableAlpha=" + source.getAlpha());
            return new NativeRowBackgroundPort(content.getContext(), background, content);
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w(MergeShadeModule.TAG, "native group background initialization failed", e);
            return null;
        }
    }

    /**
     * Clone the real row's NotificationBackgroundView drawable and current state
     * into a fresh native view. It is required because the original background
     * is a child of ExpandableNotificationRow and cannot be moved to this host.
     */
    View wrapWithNativeBackground(View content) {
        try {
            View source = backgroundView();
            if (source == null) return null;
            Drawable original = (Drawable) field(source, "mBackground");
            if (original == null || original.getConstantState() == null) return null;
            Class<?> type = source.getClass();
            Object clone = type.getConstructor(Context.class, AttributeSet.class)
                    .newInstance(source.getContext(), null);
            Drawable copied = original.getConstantState()
                    .newDrawable(source.getContext().getResources()).mutate();
            type.getMethod("setCustomBackground", Drawable.class).invoke(clone, copied);
            View background = (View) clone;
            syncNativeBackgroundView(background, source);
            float[] radii = (float[]) field(source, "mCornerRadii");
            Object rowObject = row();
            Drawable rowDrawable = rowObject instanceof View
                    ? ((View) rowObject).getBackground() : null;
            String colorInfo = "";
            if (original instanceof GradientDrawable) {
                GradientDrawable gradient = (GradientDrawable) original;
                colorInfo = " gdAlpha=" + gradient.getAlpha()
                        + " gdColor=" + gradient.getColor()
                        + " colors=" + java.util.Arrays.toString(gradient.getColors());
            }
            Log.i(MergeShadeModule.TAG, "native row background active: "
                    + background.getClass().getSimpleName()
                    + " content=" + content.getClass().getSimpleName()
                    + " source=" + source.getClass().getSimpleName()
                    + " visibility=" + source.getVisibility()
                    + " alpha=" + source.getAlpha()
                    + " tint=" + field(source, "mTintColor")
                    + " drawableAlpha=" + field(source, "mDrawableAlpha")
                    + " corner=" + radii[0] + "/" + radii[4]
                    + " drawable=" + original.getClass().getSimpleName()
                    + " drawableAlphaNow=" + original.getAlpha()
                    + " rowBackground=" + (rowDrawable == null ? "null"
                            : rowDrawable.getClass().getSimpleName())
                    + colorInfo);
            return new NativeRowBackgroundPort(content.getContext(), background, content);
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w(MergeShadeModule.TAG, "native row background unavailable", e);
            return null;
        }
    }

    /**
     * Build a generic native-style new-card background without borrowing a
     * particular notification's NativeRowStatePort (e.g. a media-only list).
     */
    static NativeRowBackgroundPort wrapWithFreshBackground(Context contentContext, View content) {
        try {
            Context sysui = MiGlassCardPort.systemUiPackageContext(contentContext);
            ClassLoader loader = MergeShadeModule.systemUiLoader();
            if (loader == null) loader = sysui.getClassLoader();
            Class<?> type = Class.forName(
                    "com.android.systemui.statusbar.notification.row.NotificationBackgroundView",
                    false, loader);
            View background = (View) type.getConstructor(Context.class, AttributeSet.class)
                    .newInstance(sysui, null);
            Resources res = sysui.getResources();
            int bgId = res.getIdentifier("notification_material_bg", "drawable", "com.android.systemui");
            type.getMethod("setCustomBackground", int.class).invoke(background, bgId);
            float radius = res.getDimension(res.getIdentifier(
                    "notification_corner_radius_small", "dimen", "com.android.systemui"));
            type.getMethod("setRadius", float.class, float.class)
                    .invoke(background, radius, radius);
            background.setAlpha(1f);
            background.setVisibility(View.VISIBLE);
            Log.i(MergeShadeModule.TAG, "fresh media card background active radius=" + radius);
            return new NativeRowBackgroundPort(contentContext, background, content);
        } catch (Throwable t) {
            Log.w(MergeShadeModule.TAG, "fresh media card background unavailable", t);
            return null;
        }
    }

    /**
     * Clone a background that is already attached to one of this host's cloned
     * rows. Used by the modal row: it needs its own NotificationBackgroundView
     * child, but cannot steal the list row's background.
     */
    static View cloneNativeBackgroundView(View source) {
        try {
            Drawable original = (Drawable) field(source, "mBackground");
            if (original == null || original.getConstantState() == null) return null;
            Class<?> type = source.getClass();
            Object clone = type.getConstructor(Context.class, AttributeSet.class)
                    .newInstance(source.getContext(), null);
            Drawable copied = original.getConstantState()
                    .newDrawable(source.getContext().getResources()).mutate();
            type.getMethod("setCustomBackground", Drawable.class).invoke(clone, copied);
            View background = (View) clone;
            syncNativeBackgroundView(background, source);
            return background;
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w(MergeShadeModule.TAG, "modal native background clone unavailable", e);
            return null;
        }
    }

    /** Keep the cloned background's state tied to the original row during refreshes. */
    boolean syncNativeBackground(View wrapper) {
        return syncNativeBackground(wrapper, false);
    }

    /**
     * Native ExpandableNotificationRowInjector.getShowChildBackground() makes
     * a group child's background visible when the group is expanded (or its
     * expansion is changing). This host owns group expansion, so the borrowed
     * original row stays collapsed and its background alpha/visibility would
     * otherwise remain hidden while the local group is expanded.
     */
    boolean syncNativeBackground(View wrapper, boolean forceChildVisible) {
        if (!(wrapper instanceof NativeRowBackgroundPort)) return false;
        try {
            View source = backgroundView();
            if (source != null) {
                View background = ((NativeRowBackgroundPort) wrapper).background;
                syncNativeBackgroundView(background, source);
                if (forceChildVisible) {
                    background.setVisibility(View.VISIBLE);
                    background.setAlpha(1f);
                    if (!loggedLocalChildBackground) {
                        loggedLocalChildBackground = true;
                        Log.i(MergeShadeModule.TAG, "native child background local expanded: "
                                + "visibility=" + background.getVisibility()
                                + " alpha=" + background.getAlpha());
                    }
                }
                return background.getVisibility() == View.VISIBLE && background.getAlpha() > 0f;
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) { }
        return false;
    }

    private static void syncNativeBackgroundView(View target, View source)
            throws ReflectiveOperationException {
        Class<?> type = target.getClass();
        type.getMethod("setTint", int.class).invoke(target,
                ((Number) field(source, "mTintColor")).intValue());
        float[] radii = (float[]) field(source, "mCornerRadii");
        type.getMethod("setRadius", float.class, float.class)
                .invoke(target, radii[0], radii[4]);
        type.getMethod("setDrawableAlpha", int.class).invoke(target,
                Math.max(0, ((Number) field(source, "mDrawableAlpha")).intValue()));
        type.getMethod("setClipTopAmount", int.class).invoke(target, intField(source, "mClipTopAmount"));
        type.getMethod("setClipBottomAmount", int.class).invoke(target, intField(source, "mClipBottomAmount"));
        type.getMethod("setTopOverlap", int.class).invoke(target, intField(source, "mTopOverlap"));
        type.getMethod("setBottomOverlap", int.class).invoke(target, intField(source, "mBottomOverlap"));
        type.getMethod("setBottomAmountClips", boolean.class).invoke(target,
                field(source, "mBottomAmountClips"));
        type.getMethod("setOnKeyguard", boolean.class).invoke(target,
                field(source, "mOnKeyguard"));
        Drawable sourceDrawable = (Drawable) field(source, "mBackground");
        Drawable targetDrawable = (Drawable) field(target, "mBackground");
        if (sourceDrawable != null && targetDrawable != null) {
            type.getMethod("setState", int[].class).invoke(target,
                    (Object) sourceDrawable.getState());
        }
        target.setAlpha(source.getAlpha());
        target.setVisibility(source.getVisibility());
    }

    /** Read the already-bound HybridNotificationView through the privacy-selected layout. */
    boolean canTransformContent() {
        try {
            Object row = row();
            return row != null && Boolean.FALSE.equals(call(row, "shouldShowPublic"));
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    Preview preview() {
        try {
            Object row = row();
            if (row == null) return null;
            boolean publicContent = Boolean.TRUE.equals(call(row, "shouldShowPublic"));
            View single = showingSingleLineView();
            if (!(single instanceof View)) {
                // Never fall back to private text when the real row requires public content.
                return publicContent ? new Preview("", "", 0) : null;
            }
            Object layout = call(row, "getShowingLayout");
            String title = textOf(call(single, "getTitleView"));
            String text = textOf(call(single, "getTextView"));
            int height = (Integer) layout.getClass().getMethod("getViewHeight", int.class, boolean.class)
                    .invoke(layout, 3, false);
            if (height <= 0) height = (Integer) field(layout, "mMinSingleLineHeight");
            if (!loggedPreview) {
                loggedPreview = true;
                Log.i(MergeShadeModule.TAG, "native single-line preview active: height=" + height);
            }
            return new Preview(title, text, height);
        } catch (ReflectiveOperationException | RuntimeException e) {
            // Avoid exposing private text on a failure resolving the native layout.
            return new Preview("", "", 0);
        }
    }

    private static String textOf(Object value) {
        if (!(value instanceof TextView)) return "";
        TextView view = (TextView) value;
        return view.getVisibility() != View.VISIBLE || view.getText() == null
                ? "" : view.getText().toString();
    }

    private static Object call(Object target, String method) throws ReflectiveOperationException {
        return target.getClass().getMethod(method).invoke(target);
    }

    private static Object field(Object target, String name) throws ReflectiveOperationException {
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch (NoSuchFieldException ignored) { }
        }
        throw new NoSuchFieldException(name);
    }
}
