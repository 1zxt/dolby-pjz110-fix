package androidx.compose.ui.platform;
public interface ViewConfiguration {
long getLongPressTimeoutMillis();
long getDoubleTapTimeoutMillis();
long getDoubleTapMinTimeMillis();
float getTouchSlop();
default float getHandwritingSlop(){return 0f;}
default float getHandwritingGestureLineMargin(){return 0f;}
default float getMaximumFlingVelocity(){return 0f;}
default float getMinimumFlingVelocity(){return 0f;}
}
