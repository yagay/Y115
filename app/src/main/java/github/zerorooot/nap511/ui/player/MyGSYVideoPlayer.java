package github.zerorooot.nap511.ui.player;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Typeface;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.util.DisplayMetrics;
import android.view.MotionEvent;
import android.view.GestureDetector;
import android.view.ViewConfiguration;
import android.view.Gravity;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.widget.FrameLayout;
import android.view.View;
import android.view.Surface;
import android.view.TextureView;
import android.os.SystemClock;
import android.widget.TextView;

import androidx.constraintlayout.widget.ConstraintLayout;

import com.elvishew.xlog.XLog;
import com.shuyu.gsyvideoplayer.subtitle.GSYSubtitleStyle;
import com.shuyu.gsyvideoplayer.utils.CommonUtil;
import com.shuyu.gsyvideoplayer.utils.GSYVideoType;
import com.shuyu.gsyvideoplayer.video.StandardGSYVideoPlayer;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Objects;

import github.zerorooot.nap511.R;
import github.zerorooot.nap511.ui.model.SubtitleStyleBean;

public class MyGSYVideoPlayer extends StandardGSYVideoPlayer {
    // 顶部右侧胶囊控制区：倍速、比例与循环控件（支持单行/双行灵活适配）
    private View mMoreScale;
    private View switchSpeed;
    private TextView tvScaleVal;
    private TextView tvSpeedVal;
    private TextView tvRepeatVal;

    // 统一的合并抽屉面板组件
    private View layoutDrawer;
    private TextView tvDrawerTitle;
    private DrawerType mCurrentDrawerType = null;
    private OnDrawerOpenListener mOnDrawerOpenListener;
    private Runnable mOnDrawerCloseListener;

    /**
     * 抽屉类型枚举：选集、倍速、画面比例、字幕、循环模式
     */
    public enum DrawerType {
        EPISODE, SPEED, SCALE, SUBTITLE, REPEAT, QUALITY, MEDIA_INFO
    }

    /**
     * 抽屉打开监听接口，用于 Activity/Fragment 动态切换 RecyclerView 适配器
     */
    public interface OnDrawerOpenListener {
        void onDrawerOpen(DrawerType type);
    }

    /**
     * 底层解码真实尺寸与旋转角度解析回调接口
     */
    public interface OnVideoDimensionResolvedListener {
        void onDimensionResolved(int width, int height, int effectiveRotation);
    }

    private OnVideoDimensionResolvedListener mOnVideoDimensionResolvedListener;

    public void setOnVideoDimensionResolvedListener(OnVideoDimensionResolvedListener listener) {
        this.mOnVideoDimensionResolvedListener = listener;
    }

    private int mType = 0;

    // 画面旋转控制：视频原生角度（元数据）与用户手动旋转偏移角度
    private int mIntrinsicRotation = 0;
    private int mCustomRotation = 0;

    long forwardRewindIncrementMs = 10000;
    private boolean holdSpeedEnabled = true;
    private boolean holdSpeedActive = false;
    private float savedSpeed = 1f;
    private final Handler seekFeedbackHandler = new Handler(Looper.getMainLooper());
    private final Runnable hideSeekFeedback = this::dismissProgressDialog;
    // The playback state and the user-selected control visibility are independent.
    private boolean controlsWanted = false;
    private boolean surfaceActive, surfaceMoved, surfaceLongPress, surfaceMultiTouch;
    private float surfaceDownX, surfaceDownY;
    private GestureDetector surfaceGestures;
    private TextView gestureFeedback;
    private boolean feedbackVisible;
    private boolean seekFeedbackActive;
    private enum FeedbackKind { SEEK, VOLUME, BRIGHTNESS, SPEED }
    private FeedbackKind feedbackKind = FeedbackKind.SEEK;
    private int safeLeft, safeTop, safeRight, safeBottom;
    private boolean loadingDisabled;
    private Runnable onRepairVideo;
    private long renderGeneration;
    private long lastTextureUpdateMs;

    public void setOnRepairVideo(Runnable action) { onRepairVideo = action; }
    public long getRenderGeneration() { return renderGeneration; }
    public long getLastTextureUpdateMs() { return lastTextureUpdateMs; }
    public boolean isTextureRender() {
        return mTextureView != null && mTextureView.getShowView() instanceof TextureView;
    }
    public boolean hasValidVideoSurface() { return mSurface != null && mSurface.isValid(); }
    public boolean isVideoRenderVisible() {
        View render = mTextureView == null ? null : mTextureView.getShowView();
        return render != null && render.isAttachedToWindow() && render.isShown()
                && render.getAlpha() > 0f && render.getWidth() > 0 && render.getHeight() > 0
                && mTextureViewContainer != null && mTextureViewContainer.isShown();
    }
    public boolean isVideoCoverVisible() {
        return mThumbImageViewLayout != null && mThumbImageViewLayout.isShown()
                && mThumbImageViewLayout.getAlpha() > 0f;
    }

    @Override public void onSurfaceAvailable(Surface surface) {
        renderGeneration++;
        lastTextureUpdateMs = 0L;
        super.onSurfaceAvailable(surface);
    }

    @Override public boolean onSurfaceDestroyed(Surface surface) {
        // A late destruction callback from the previous render view must not detach the new output.
        if (mSurface != null && mSurface != surface) {
            releaseSurface(surface);
            return true;
        }
        renderGeneration++;
        lastTextureUpdateMs = 0L;
        mSurface = null;
        if (!isCurrentMediaListener()) {
            releaseSurface(surface);
            return true;
        }
        return super.onSurfaceDestroyed(surface);
    }

    @Override public void onSurfaceUpdated(Surface surface) {
        if (surface != mSurface) return;
        lastTextureUpdateMs = SystemClock.elapsedRealtime();
        super.onSurfaceUpdated(surface);
    }

    /** Keep GSY as the sole owner of the render target; do not replace ExoPlayer or its source. */
    public boolean repairVideoSurface(boolean recreate) {
        if (!isAttachedToWindow() || !isCurrentMediaListener() || !mHadPlay
                || mTextureViewContainer == null) return false;
        if (mThumbImageViewLayout != null) mThumbImageViewLayout.setVisibility(INVISIBLE);
        mTextureViewContainer.setVisibility(VISIBLE);
        mTextureViewContainer.setAlpha(1f);
        if (recreate || !hasValidVideoSurface() || mTextureView == null
                || mTextureView.getShowView() == null) {
            // GSY's addTextureView replaces the render child and delivers the new surface callback.
            addTextureView();
            if (mTextureView != null) mTextureView.onResume();
        } else {
            View render = mTextureView.getShowView();
            render.setVisibility(VISIBLE);
            render.setAlpha(1f);
            setDisplay(mSurface);
        }
        applyEffectiveRotation();
        mTextureViewContainer.requestLayout();
        return true;
    }
    private final Runnable revealLoading = () -> {
        if (!loadingDisabled && mLoadingProgressBar != null &&
                (mCurrentState == CURRENT_STATE_PREPAREING || mCurrentState == CURRENT_STATE_PLAYING_BUFFERING_START)) {
            mLoadingProgressBar.setAlpha(0.8f);
        }
    };
    private final Runnable hideGestureFeedback = this::clearGestureFeedback;

    public void configureY115Gestures(boolean holdSpeed, int seekSeconds, int hideSeconds) {
        holdSpeedEnabled = holdSpeed;
        forwardRewindIncrementMs = Math.max(5, Math.min(60, seekSeconds)) * 1000L;
        setDismissControlTime(Math.max(1, Math.min(15, hideSeconds)) * 1000);
    }

    @Override
    protected void touchLongPress(MotionEvent event) {
        if (!holdSpeedEnabled || holdSpeedActive || mLockCurScreen || isAnyDrawerShowing()
                || mCurrentState != CURRENT_STATE_PLAYING || getWidth() <= 0) return;
        float x = event.getX();
        if (x > getWidth() * 0.3f && x < getWidth() * 0.7f) return;
        savedSpeed = getSpeed();
        holdSpeedActive = true;
        setSpeed(2f, true);
        setSpeedText("2.0x");
        showGestureFeedback("2×", FeedbackKind.SPEED, 0);
    }

    public void endTemporarySpeed() {
        if (!holdSpeedActive) return;
        holdSpeedActive = false;
        setSpeed(savedSpeed, true);
        setSpeedText(savedSpeed == 1f ? "倍速" : savedSpeed + "x");
        clearGestureFeedback();
    }

    private boolean isOngoingPlayback() {
        return mCurrentState == CURRENT_STATE_PLAYING || mCurrentState == CURRENT_STATE_PAUSE
                || mCurrentState == CURRENT_STATE_PLAYING_BUFFERING_START
                || mCurrentState == CURRENT_STATE_PREPAREING;
    }

    private GestureDetector surfaceDetector() {
        if (surfaceGestures == null) {
            surfaceGestures = new GestureDetector(getContext(), new GestureDetector.SimpleOnGestureListener() {
                @Override public boolean onDown(MotionEvent e) { return true; }
                @Override public boolean onSingleTapConfirmed(MotionEvent e) {
                    if (!surfaceMoved && !surfaceMultiTouch && !surfaceLongPress && isOngoingPlayback()) {
                        onClickUiToggle(e);
                    }
                    return true;
                }
                @Override public boolean onDoubleTap(MotionEvent e) {
                    if (!mLockCurScreen && !isAnyDrawerShowing() && !surfaceMultiTouch) touchDoubleUp(e);
                    return true;
                }
                @Override public void onLongPress(MotionEvent e) {
                    surfaceLongPress = true;
                    if (!surfaceMoved && !surfaceMultiTouch) touchLongPress(e);
                }
            });
        }
        return surfaceGestures;
    }

    private void cancelSurfaceDetector(MotionEvent source) {
        MotionEvent cancel = MotionEvent.obtain(source);
        cancel.setAction(MotionEvent.ACTION_CANCEL);
        try { surfaceDetector().onTouchEvent(cancel); } finally { cancel.recycle(); }
    }

    private void finishSurfaceTouch(boolean commit) {
        if (!commit) mChangePosition = mChangeVolume = mBrightness = false;
        endTemporarySpeed();
        touchSurfaceUp();
        mChangePosition = mChangeVolume = mBrightness = false;
        mTouchingProgressBar = false;
        surfaceActive = false;
        startProgressTimer();
        if (controlsWanted && !isAnyDrawerShowing()) startDismissControlViewTimer();
        if (!controlsWanted && isOngoingPlayback()) super.hideAllWidget();
    }

    @Override
    public boolean onTouch(View v, MotionEvent event) {
        if (v.getId() != R.id.surface_container) return super.onTouch(v, event);
        final int action = event.getActionMasked();
        // Preserve the library's normal/error/completion retry and start affordances.
        if (!surfaceActive && !isOngoingPlayback()) return super.onTouch(v, event);
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                surfaceActive = true;
                surfaceMoved = surfaceLongPress = surfaceMultiTouch = false;
                surfaceDownX = event.getX();
                surfaceDownY = event.getY();
                touchSurfaceDown(surfaceDownX, surfaceDownY);
                if (controlsWanted) cancelDismissControlViewTimer();
                surfaceDetector().onTouchEvent(event);
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                surfaceMultiTouch = true;
                cancelSurfaceDetector(event);
                finishSurfaceTouch(false);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!surfaceActive || surfaceMultiTouch) return true;
                float dx = event.getX() - surfaceDownX;
                float dy = event.getY() - surfaceDownY;
                float threshold = Math.max(ViewConfiguration.get(getContext()).getScaledTouchSlop(),
                        16 * getResources().getDisplayMetrics().density);
                if (!surfaceMoved && !surfaceLongPress && (Math.abs(dx) > threshold || Math.abs(dy) > threshold)) {
                    surfaceMoved = true;
                    cancelSurfaceDetector(event);
                    if (!mLockCurScreen && !isAnyDrawerShowing() && mHadPlay
                            && (mIfCurrentIsFullscreen ? mIsTouchWigetFull : mIsTouchWiget)) {
                        cancelProgressTimer();
                        if (Math.abs(dx) >= Math.abs(dy)) {
                            mChangePosition = true;
                            mDownPosition = getCurrentPositionWhenPlaying();
                            mSeekTimePosition = mDownPosition;
                        } else if (surfaceDownX < v.getWidth() / 2f) {
                            mBrightness = true;
                        } else {
                            mChangeVolume = true;
                            AudioManager audio = (AudioManager) getContext().getSystemService(Context.AUDIO_SERVICE);
                            if (audio != null) mGestureDownVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
                        }
                    }
                }
                if (surfaceMoved && !holdSpeedActive && !surfaceLongPress) {
                    touchSurfaceMove(dx, event.getY() - mDownY, event.getY());
                } else if (!surfaceLongPress) {
                    surfaceDetector().onTouchEvent(event);
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (!surfaceActive) return true;
                if (!surfaceMoved && !surfaceLongPress && !surfaceMultiTouch) surfaceDetector().onTouchEvent(event);
                else cancelSurfaceDetector(event);
                // The double-tap HUD is independently timed; do not dismiss it on the second UP.
                boolean keepSeekFeedback = feedbackVisible && !surfaceMoved && !surfaceLongPress && !surfaceMultiTouch;
                if (keepSeekFeedback) {
                    mTouchingProgressBar = false;
                    surfaceActive = false;
                    startProgressTimer();
                    if (controlsWanted && !isAnyDrawerShowing()) startDismissControlViewTimer();
                } else {
                    finishSurfaceTouch(!surfaceMultiTouch);
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                cancelSurfaceDetector(event);
                if (surfaceActive) finishSurfaceTouch(false);
                return true;
            default:
                return true;
        }
    }

    private int dp(float n) { return Math.round(n * getResources().getDisplayMetrics().density); }

    // HUD is placed at the top/side edges, never over the centre or subtitle area.
    public void setFeedbackSafeInsets(int left, int top, int right, int bottom) {
        safeLeft = left; safeTop = top; safeRight = right; safeBottom = bottom;
        positionGestureFeedback();
        if (mLoadingProgressBar != null && mLoadingProgressBar.getLayoutParams() instanceof ConstraintLayout.LayoutParams) {
            ConstraintLayout.LayoutParams lp = (ConstraintLayout.LayoutParams) mLoadingProgressBar.getLayoutParams();
            lp.topMargin = safeTop + dp(8);
            lp.setMarginEnd(safeRight + dp(12));
            mLoadingProgressBar.setLayoutParams(lp);
        }
    }

    private void positionGestureFeedback() {
        if (gestureFeedback == null) return;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) gestureFeedback.getLayoutParams();
        int horizontal = feedbackKind == FeedbackKind.BRIGHTNESS ? Gravity.LEFT :
                feedbackKind == FeedbackKind.VOLUME ? Gravity.RIGHT : Gravity.CENTER_HORIZONTAL;
        lp.gravity = Gravity.TOP | horizontal;
        lp.leftMargin = safeLeft + dp(12);
        lp.rightMargin = safeRight + dp(12);
        lp.topMargin = safeTop + dp(8) + (controlsWanted ? dp(56) : 0);
        lp.bottomMargin = 0;
        gestureFeedback.setLayoutParams(lp);
    }

    private void showGestureFeedback(String text, FeedbackKind kind, long hideAfterMs) {
        if (gestureFeedback == null) {
            gestureFeedback = new TextView(getContext());
            gestureFeedback.setTextColor(0xF5FFFFFF);
            gestureFeedback.setTextSize(13f);
            gestureFeedback.setGravity(Gravity.CENTER);
            gestureFeedback.setIncludeFontPadding(false);
            gestureFeedback.setSingleLine(true);
            gestureFeedback.setPadding(dp(8), dp(4), dp(8), dp(4));
            gestureFeedback.setShadowLayer(dp(2), 0, dp(1), 0x99000000);
            GradientDrawable background = new GradientDrawable();
            background.setColor(0x66000000);
            background.setCornerRadius(dp(9));
            gestureFeedback.setBackground(background);
            gestureFeedback.setClickable(false);
            gestureFeedback.setFocusable(false);
            gestureFeedback.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            addView(gestureFeedback, lp);
        }
        boolean changed = feedbackKind != kind || !feedbackVisible;
        feedbackKind = kind;
        seekFeedbackActive = kind == FeedbackKind.SEEK;
        if (changed) positionGestureFeedback();
        if (!text.contentEquals(gestureFeedback.getText())) gestureFeedback.setText(text);
        if (!feedbackVisible) gestureFeedback.bringToFront();
        gestureFeedback.setVisibility(VISIBLE);
        feedbackVisible = true;
        if (!seekFeedbackActive && !controlsWanted && mBottomProgressBar != null) mBottomProgressBar.setVisibility(INVISIBLE);
        seekFeedbackHandler.removeCallbacks(hideGestureFeedback);
        if (hideAfterMs > 0) seekFeedbackHandler.postDelayed(hideGestureFeedback, hideAfterMs);
    }

    private void clearGestureFeedback() {
        if (gestureFeedback != null) gestureFeedback.setVisibility(GONE);
        feedbackVisible = false;
        seekFeedbackActive = false;
        if (!controlsWanted && isOngoingPlayback() && mBottomProgressBar != null) mBottomProgressBar.setVisibility(INVISIBLE);
        if (seekFeedbackHandler != null) seekFeedbackHandler.removeCallbacks(hideGestureFeedback);
    }

    @Override protected void showProgressDialog(float deltaX, String seekTime, long seekTimePosition,
                                                String totalTime, long totalTimeDuration) {
        showGestureFeedback(seekTime + " / " + totalTime, FeedbackKind.SEEK, 0);
        if (!controlsWanted && mBottomProgressBar != null && totalTimeDuration > 0) {
            mBottomProgressBar.setProgress((int)(seekTimePosition * 100 / totalTimeDuration));
            mBottomProgressBar.setVisibility(VISIBLE);
        }
    }
    @Override protected void dismissProgressDialog() { clearGestureFeedback(); }
    @Override protected void showVolumeDialog(float deltaY, int volumePercent) {
        showGestureFeedback("音量 " + Math.max(0, Math.min(100, volumePercent)) + "%", FeedbackKind.VOLUME, 0);
    }
    @Override protected void dismissVolumeDialog() { clearGestureFeedback(); }
    @Override protected void showBrightnessDialog(float percent) {
        showGestureFeedback("亮度 " + Math.max(0, Math.min(100, Math.round(percent * 100))) + "%", FeedbackKind.BRIGHTNESS, 0);
    }
    @Override protected void dismissBrightnessDialog() { clearGestureFeedback(); }

    @Override protected void setViewShowState(View view, int visibility) {
        if (view != null && view == mBottomProgressBar && visibility == VISIBLE &&
                isOngoingPlayback() && !controlsWanted && !seekFeedbackActive) visibility = INVISIBLE;
        super.setViewShowState(view, visibility);
        // The transport button belongs to our bottom bar, not the library's central loading overlay.
        // Keep the button in sync even when GSY independently hides it during buffering/preparing.
        if (view == mStartButton || view == mBottomContainer) syncTransportButton();
    }

    private void syncTransportButton() {
        if (mStartButton == null || mBottomContainer == null) return;
        boolean visible = mBottomContainer.getVisibility() == VISIBLE && !mLockCurScreen;
        int target = visible ? VISIBLE : INVISIBLE;
        if (mStartButton.getVisibility() != target) mStartButton.setVisibility(target);
        if (visible) updateStartImage();
    }

    @Override protected void resolveUIState(int state) {
        super.resolveUIState(state);
        // Never let the opaque thumbnail hide an already prepared video.
        if ((state == CURRENT_STATE_PLAYING || state == CURRENT_STATE_PLAYING_BUFFERING_START
                || state == CURRENT_STATE_PAUSE) && mThumbImageViewLayout != null) {
            mThumbImageViewLayout.setVisibility(INVISIBLE);
        }
        // A brief seek-related buffer should not flash the spinner or the full controls.
        if (isOngoingPlayback() && !controlsWanted) super.hideAllWidget();
        syncTransportButton();
        if (seekFeedbackHandler != null) {
            seekFeedbackHandler.removeCallbacks(revealLoading);
            if (mLoadingProgressBar != null) {
                mLoadingProgressBar.setAlpha(0f);
                if (!loadingDisabled && (state == CURRENT_STATE_PREPAREING || state == CURRENT_STATE_PLAYING_BUFFERING_START))
                    seekFeedbackHandler.postDelayed(revealLoading, 700);
            }
        }
    }

    @Override protected void hideAllWidget() {
        if (isAnyDrawerShowing()) return;
        controlsWanted = false;
        super.hideAllWidget();
        positionGestureFeedback();
    }
    private TextView batteryTextView;
    private TextView timeTextView;
    private View layoutStatusInfo;

    public static String TAG = "MyGSYVideoPlayer";

    // 独立的 UI 主线程定时器，独立于 GSY 播放状态
    private final Handler mClockHandler = new Handler(Looper.getMainLooper());
    private final Runnable mClockRunnable = new Runnable() {
        @Override
        public void run() {
            setBatteryAndTime();
            // 每 1000ms 刷新一次，确保即使暂停也能每秒更新
            mClockHandler.postDelayed(this, 1000);
        }
    };

    public MyGSYVideoPlayer(Context context) {
        super(context);
    }

    public MyGSYVideoPlayer(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    @Override
    public String getPlayTag() {
        return TAG;
    }

    @Override
    protected void init(Context context) {
        super.init(context);
        GSYVideoType.setShowType(GSYVideoType.SCREEN_TYPE_DEFAULT);
        initView();
    }

    public void setHideLoadingView(boolean hide) {
        loadingDisabled = hide;
        View loadingLayout = findViewById(R.id.startAndLoadLayout);
        if (loadingLayout != null) loadingLayout.setVisibility(hide ? GONE : VISIBLE);
        if (hide) seekFeedbackHandler.removeCallbacks(revealLoading);
    }

    /**
     * 设置抽屉打开监听器
     */
    public void setOnDrawerOpenListener(OnDrawerOpenListener listener) {
        this.mOnDrawerOpenListener = listener;
    }

    public void setOnDrawerCloseListener(Runnable listener) {
        this.mOnDrawerCloseListener = listener;
    }

    /**
     * 获取当前打开的抽屉类型
     */
    public DrawerType getCurrentDrawerType() {
        return mCurrentDrawerType;
    }

    private void initView() {
        batteryTextView = findViewById(R.id.batteryTextView);
        timeTextView = findViewById(R.id.timeTextView);
        layoutStatusInfo = findViewById(R.id.layout_status_info);

        mMoreScale = findViewById(R.id.moreScale);
        switchSpeed = findViewById(R.id.switchSpeed);
        tvScaleVal = findViewById(R.id.tv_scale_val);
        tvSpeedVal = findViewById(R.id.tv_speed_val);
        // 循环模式胶囊：上行显示当前模式的两字缩写（暂停/连播/列表/单集）
        View switchRepeat = findViewById(R.id.switchRepeat);
        tvRepeatVal = findViewById(R.id.tv_repeat_val);
        TextView switchEpisode = findViewById(R.id.switchEpisode);
        TextView switchSubtitle = findViewById(R.id.switchSubtitle);

        // 绑定统一的右侧抽屉面板及其组件
        layoutDrawer = findViewById(R.id.layout_drawer);
        tvDrawerTitle = findViewById(R.id.tv_drawer_title);
        View closeDrawer = findViewById(R.id.close_drawer);

        // 底部各按钮绑定点击事件，打开对应类型的抽屉
        if (switchEpisode != null) {
            switchEpisode.setOnClickListener(v -> openDrawer(DrawerType.EPISODE, "选集"));
        }
        if (switchSpeed != null) {
            switchSpeed.setOnClickListener(v -> openDrawer(DrawerType.SPEED, "播放倍速"));
        }
        if (mMoreScale != null) {
            mMoreScale.setOnClickListener(v -> openDrawer(DrawerType.SCALE, "画面比例"));
        }
        if (switchRepeat != null) {
            switchRepeat.setOnClickListener(v -> openDrawer(DrawerType.REPEAT, "循环模式"));
        }
        if (switchSubtitle != null) {
            switchSubtitle.setOnClickListener(v -> openDrawer(DrawerType.SUBTITLE, mTitleTextView.getText() + " " + CommonUtil.stringForTime(getDuration())));
        }

        View quality = findViewById(R.id.switchQuality);
        if (quality != null) {
            quality.setOnClickListener(v -> openDrawer(DrawerType.QUALITY, "视频画质"));
            quality.setOnLongClickListener(v -> {
                openDrawer(DrawerType.MEDIA_INFO, "媒体信息");
                return true;
            });
            quality.setContentDescription("视频画质，长按查看媒体信息");
        }

        // 抽屉关闭按钮事件
        if (closeDrawer != null) {
            closeDrawer.setOnClickListener(v -> hideAllDrawers());
        }

        View more = findViewById(R.id.player_more);
        if (more != null) more.setOnClickListener(this::showPlaybackMenu);
        updateLayoutForOrientation();
    }

    @Override
    protected void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        updateLayoutForOrientation();
    }

    private void updateLayoutForOrientation() {
        // One responsive control layout for both orientations. Never reapply legacy dock constraints.
    }

    private void showPlaybackMenu(View anchor) {
        cancelDismissControlViewTimer();
        android.view.ContextThemeWrapper theme = new android.view.ContextThemeWrapper(
                getContext(), androidx.appcompat.R.style.ThemeOverlay_AppCompat_Dark);
        androidx.appcompat.widget.PopupMenu popup = new androidx.appcompat.widget.PopupMenu(theme, anchor);
        android.view.Menu menu = popup.getMenu();
        TextView star = findViewById(R.id.btn_star);
        View discard = findViewById(R.id.btn_discard);
        String starLabel = star != null && "⭐".contentEquals(star.getText()) ? "取消收藏" : "收藏";
        menu.add(0, 1, 0, "画面比例 · " + (tvScaleVal == null ? "默认" : tvScaleVal.getText()));
        menu.add(0, 2, 1, "循环模式 · " + (tvRepeatVal == null ? "" : tvRepeatVal.getText()));
        menu.add(0, 3, 2, "字幕");
        menu.add(0, 4, 3, "媒体信息");
        menu.add(0, 5, 4, starLabel).setEnabled(star != null && star.isEnabled());
        menu.add(0, 6, 5, "移除").setEnabled(discard != null && discard.isEnabled());
        menu.add(0, 8, 6, "修复视频画面").setEnabled(onRepairVideo != null && mHadPlay);
        if (timeTextView != null && batteryTextView != null)
            menu.add(0, 7, 6, timeTextView.getText() + "  " + batteryTextView.getText()).setEnabled(false);
        popup.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1: openDrawer(DrawerType.SCALE, "画面比例"); break;
                case 2: openDrawer(DrawerType.REPEAT, "循环模式"); break;
                case 3: openDrawer(DrawerType.SUBTITLE, mTitleTextView.getText() + " " + CommonUtil.stringForTime(getDuration())); break;
                case 4: openDrawer(DrawerType.MEDIA_INFO, "媒体信息"); break;
                case 5: if (star != null && star.isEnabled()) star.performClick(); break;
                case 6: if (discard != null && discard.isEnabled()) discard.performClick(); break;
                case 8: if (onRepairVideo != null) onRepairVideo.run(); break;
                default: return false;
            }
            return true;
        });
        popup.setOnDismissListener(menuPopup -> {
            if (controlsWanted && !isAnyDrawerShowing()) startDismissControlViewTimer();
        });
        popup.show();
    }

    /**
     * View 挂载到窗口时启动定时器
     */
    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        startClockTimer();
    }

    /**
     * View 销毁离开窗口时停止定时器，防止内存泄漏
     */
    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        stopClockTimer();
        endTemporarySpeed();
        seekFeedbackHandler.removeCallbacksAndMessages(null);
        clearGestureFeedback();
        surfaceActive = false;
        surfaceGestures = null;
    }

    private void startClockTimer() {
        stopClockTimer();
        mClockHandler.post(mClockRunnable);
    }

    private void stopClockTimer() {
        mClockHandler.removeCallbacks(mClockRunnable);
    }


    @Override
    public int getLayoutId() {
        return R.layout.video_layout_preview;
    }

    private void setBatteryAndTime() {
        if (batteryTextView == null || timeTextView == null || getContext() == null) {
            return;
        }

        // 获取电量与充电状态
        Intent batteryStatus = getContext().registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (batteryStatus != null) {
            int level = batteryStatus.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = batteryStatus.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
            int status = batteryStatus.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            boolean isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING
                    || status == BatteryManager.BATTERY_STATUS_FULL;

            int batteryPct = (scale > 0) ? (level * 100 / scale) : 100;
            batteryTextView.setText(batteryPct + "%" + (isCharging ? " ⚡" : ""));
        }

        // 规范为设计图样式的极简 HH:mm
        timeTextView.setText(new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date()));
    }

    private void resolveTypeUI() {
        if (!mHadPlay) return;
        String scaleText = "默认";
        if (mType == 1) {
            scaleText = "16:9";
            GSYVideoType.setShowType(GSYVideoType.SCREEN_TYPE_16_9);
        } else if (mType == 2) {
            scaleText = "4:3";
            GSYVideoType.setShowType(GSYVideoType.SCREEN_TYPE_4_3);
        } else if (mType == 3) {
            scaleText = "全屏";
            GSYVideoType.setShowType(GSYVideoType.SCREEN_TYPE_FULL);
        } else if (mType == 4) {
            scaleText = "拉伸";
            GSYVideoType.setShowType(GSYVideoType.SCREEN_MATCH_FULL);
        } else if (mType == 0) {
            scaleText = "默认";
            GSYVideoType.setShowType(GSYVideoType.SCREEN_TYPE_DEFAULT);
        }

        // 优先更新双行胶囊中的比例数值，兼容原单行 TextView 模式
        if (tvScaleVal != null) {
            tvScaleVal.setText(scaleText);
        } else if (mMoreScale instanceof TextView) {
            ((TextView) mMoreScale).setText(scaleText);
        }

        changeTextureViewShowType();
        if (mTextureView != null) mTextureView.requestLayout();
    }

    public void forwardOrRewind(long time) {
        long totalTimeDuration = getDuration();
        if (totalTimeDuration <= 0 || !mHadPlay) return;
        mSeekTimePosition = Math.max(0L, Math.min(totalTimeDuration, getGSYVideoManager().getCurrentPosition() + time));
        String seekTime = CommonUtil.stringForTime(mSeekTimePosition);
        String totalTime = CommonUtil.stringForTime(totalTimeDuration);
        getGSYVideoManager().seekTo(mSeekTimePosition);
        refreshSubtitleAfterSeek(mSeekTimePosition);

        seekFeedbackHandler.removeCallbacks(hideSeekFeedback);
        showProgressDialog(time, seekTime, mSeekTimePosition, totalTime, totalTimeDuration);
        seekFeedbackHandler.postDelayed(hideSeekFeedback, 500);
        if (!controlsWanted && isOngoingPlayback()) super.hideAllWidget();
    }

    private void checkAndNotifyDimensions() {
        int w = getCurrentVideoWidth();
        int h = getCurrentVideoHeight();
        if (w > 0 && h > 0 && mOnVideoDimensionResolvedListener != null) {
            mOnVideoDimensionResolvedListener.onDimensionResolved(w, h, getEffectiveRotation());
        }
    }

    @Override
    public void onVideoSizeChanged() {
        super.onVideoSizeChanged();
        checkAndNotifyDimensions();
    }

    @Override
    public void onInfo(int what, int extra) {
        if (getGSYVideoManager() != null && what == getGSYVideoManager().getRotateInfoFlag()) {
            XLog.d(TAG + " 收到视频原生旋转信息: " + extra);
            mIntrinsicRotation = extra;
            applyEffectiveRotation();
            // 原生旋转角度更新后重新核验视觉宽高，确保 90° 旋转视频能够成功纠正为竖屏
            checkAndNotifyDimensions();
            return;
        }
        super.onInfo(what, extra);
    }

    @Override
    protected boolean setUp(String url, boolean cacheWithPlay, java.io.File cachePath, String title, boolean changeState) {
        // 装载或切换新视频时，自动复位画面旋转角度
        XLog.d(TAG + " setUp 自动复位画面旋转角度为 0");
        mIntrinsicRotation = 0;
        mCustomRotation = 0;
        mRotate = 0;
        return super.setUp(url, cacheWithPlay, cachePath, title, changeState);
    }

    /**
     * 相对增减视频画面旋转角度（顺时针为正，逆时针为负）
     *
     * @param deltaDegrees 旋转增量（例如 90, -90）
     */
    public void rotateVideo(int deltaDegrees) {
        mCustomRotation = (mCustomRotation + deltaDegrees) % 360;
        if (mCustomRotation < 0) {
            mCustomRotation += 360;
        }
        XLog.d(TAG + " rotateVideo: delta=" + deltaDegrees + ", customRotation=" + mCustomRotation);
        applyEffectiveRotation();
    }

    /**
     * 重置自定义视频画面旋转角度为 0°
     */
    public void resetVideoRotation() {
        XLog.d(TAG + " resetVideoRotation: 重置自定义旋转为 0");
        mCustomRotation = 0;
        applyEffectiveRotation();
    }

    /**
     * 合成原生角度与用户自定义角度并应用到渲染视图 (TextureView)
     */
    private void applyEffectiveRotation() {
        int effective = (mIntrinsicRotation + mCustomRotation) % 360;
        if (effective < 0) {
            effective += 360;
        }
        mRotate = effective;
        XLog.d(TAG + " applyEffectiveRotation: intrinsic=" + mIntrinsicRotation
                + ", custom=" + mCustomRotation + ", effective=" + effective);
        if (mTextureView != null) {
            mTextureView.setRotation(effective);
            mTextureView.requestLayout();
        }
    }

    public int getCustomRotation() {
        return mCustomRotation;
    }

    public int getIntrinsicRotation() {
        return mIntrinsicRotation;
    }

    public int getEffectiveRotation() {
        return (mIntrinsicRotation + mCustomRotation) % 360;
    }

    public void playNext(String url, String title) {
        endTemporarySpeed();
        seekFeedbackHandler.removeCallbacksAndMessages(null);
        dismissProgressDialog();
        setUp(url, mCache, null, title, true);
        mTitleTextView.setText(title);
        startPlayLogic();
    }

    @Override
    protected void updateStartImage() {
        if (mStartButton instanceof android.widget.ImageView) {
            android.widget.ImageView image = (android.widget.ImageView) mStartButton;
            boolean playing = mCurrentState == CURRENT_STATE_PLAYING
                    || mCurrentState == CURRENT_STATE_PLAYING_BUFFERING_START;
            int icon = playing ? R.drawable.ic_y115_pause
                    : mCurrentState == CURRENT_STATE_ERROR ? R.drawable.ic_y115_retry : R.drawable.ic_y115_play;
            Object previousIcon = image.getTag(R.id.start);
            if (!(previousIcon instanceof Integer) || ((Integer) previousIcon) != icon) {
                image.setImageResource(icon);
                image.setTag(R.id.start, icon);
            }
            image.setContentDescription(playing ? "暂停" : mCurrentState == CURRENT_STATE_ERROR ? "重试" : "播放");
        } else {
            super.updateStartImage();
        }
    }

    @Override
    protected void changeUiToPreparingShow() {
        super.changeUiToPreparingShow();
        if (!controlsWanted) super.hideAllWidget();
    }

    @Override
    protected void changeUiToPlayingBufferingShow() {
        super.changeUiToPlayingBufferingShow();
        if (!controlsWanted) super.hideAllWidget();
    }

    @Override
    protected void changeUiToPlayingBufferingClear() {
        super.changeUiToPlayingBufferingClear();
    }

    @Override
    public void touchDoubleUp(MotionEvent event) {
        float x = event.getX();
        int screenWidth = getWidth();
        if (screenWidth <= 0) return;

        if (x <= screenWidth * 0.3) {
            forwardOrRewind(forwardRewindIncrementMs * (-1));
        } else if (x > screenWidth * 0.3 && x < screenWidth * 0.7) {
            if (!mHadPlay) return;
            clickStartIcon();
            if (!controlsWanted && isOngoingPlayback()) super.hideAllWidget();
        } else if (x >= screenWidth * 0.7) {
            forwardOrRewind(forwardRewindIncrementMs);
        }
    }

    /**
     * 打开指定类型的抽屉并更新标题
     *
     * @param type  抽屉类型 (选集/倍速/画面比例)
     * @param title 抽屉标题文本
     */
    public void openDrawer(DrawerType type, String title) {
        if (layoutDrawer != null) {
            // 如果当前点击的抽屉已经处于显示状态，再次点击时则进行关抽屉切换
            if (layoutDrawer.getVisibility() == VISIBLE && mCurrentDrawerType == type) {
                hideAllDrawers();
                return;
            }
            if (tvDrawerTitle != null) {
                tvDrawerTitle.setText(title);
            }
            mCurrentDrawerType = type;
            layoutDrawer.setVisibility(VISIBLE);
            if (mOnDrawerOpenListener != null) {
                mOnDrawerOpenListener.onDrawerOpen(type);
            }
        }
    }

    /**
     * 隐藏抽屉面板
     */
    public void hideAllDrawers() {
        if (layoutDrawer != null) {
            layoutDrawer.setVisibility(GONE);
        }
        mCurrentDrawerType = null;
        if (mOnDrawerCloseListener != null) mOnDrawerCloseListener.run();
    }

    /**
     * 判断当前抽屉面板是否正在显示
     */
    public boolean isAnyDrawerShowing() {
        return layoutDrawer != null && layoutDrawer.getVisibility() == VISIBLE;
    }

    @Override
    protected void onClickUiToggle(MotionEvent e) {
        if (isAnyDrawerShowing()) {
            hideAllDrawers();
            return;
        }
        if (mLockCurScreen || !isOngoingPlayback()) {
            super.onClickUiToggle(e);
            return;
        }
        // Null is an automatic library callback, not an intentional screen tap.
        if (e == null) return;
        controlsWanted = !controlsWanted;
        positionGestureFeedback();
        if (controlsWanted) {
            if (mCurrentState == CURRENT_STATE_PLAYING) super.changeUiToPlayingShow();
            else if (mCurrentState == CURRENT_STATE_PAUSE) super.changeUiToPauseShow();
            else if (mCurrentState == CURRENT_STATE_PREPAREING) super.changeUiToPreparingShow();
            else if (mCurrentState == CURRENT_STATE_PLAYING_BUFFERING_START) super.changeUiToPlayingBufferingShow();
            syncTransportButton();
            startDismissControlViewTimer();
        } else {
            super.hideAllWidget();
            cancelDismissControlViewTimer();
        }
    }

    public void setAspectScale(int type) {
        mType = type;
        resolveTypeUI();
    }

    /**
     * 设置倍速按钮展示文案
     * 针对双行胶囊布局进行智能格式化（如 1.0x / 1.5x），避免顶部数值与底部“倍速”标签重复
     */
    public void setQualityText(String text) {
        TextView label = findViewById(R.id.tv_quality_val);
        if (label != null && !text.contentEquals(label.getText())) label.setText(text);
    }

    public void setSpeedText(String text) {
        if (tvSpeedVal != null) {
            if ("倍速".equals(text) || "1.0X".equalsIgnoreCase(text) || "1.0".equalsIgnoreCase(text)) {
                tvSpeedVal.setText("1x");
            } else {
                tvSpeedVal.setText(text.replaceAll("\\.0[xX]$", "x").toLowerCase(Locale.ROOT));
            }
        } else if (switchSpeed instanceof TextView) {
            ((TextView) switchSpeed).setText(text);
        }
    }

    /**
     * 设置循环模式胶囊的上行缩写文字（如 暂停 / 连播 / 列表 / 单集）
     *
     * 胶囊控件归播放器自身所有，因此与 {@link #setSpeedText(String)} 一样
     * 由播放器提供 setter，外部（VideoDrawerController）只传入已算好的文案。
     *
     * @param text 两字缩写；为 null 时忽略
     */
    public void setRepeatModeText(String text) {
        if (tvRepeatVal != null && text != null) {
            tvRepeatVal.setText(text);
        }
    }

    /**
     * 应用字幕样式设置 (字号、颜色、背景色、字体、加粗)
     */
    public void applySubtitleStyle(SubtitleStyleBean styleBean) {
        if (styleBean == null) return;
        GSYSubtitleStyle style = new GSYSubtitleStyle.Builder()
                .setTextSizeSp(styleBean.getTextSizeSp())
                .setTextColor(styleBean.getTextColor())
                .setBackgroundColor(styleBean.getBackgroundColor())
                .build();
        setSubtitleStyle(style);

        if (mSubtitleView != null) {
            int styleFlags = styleBean.isBold() ? Typeface.BOLD : Typeface.NORMAL;
            mSubtitleView.setTypeface(styleBean.getFontFamily().getTypeface(), styleFlags);
        }
    }

}