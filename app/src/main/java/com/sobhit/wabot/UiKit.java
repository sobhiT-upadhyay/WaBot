package com.sobhit.wabot;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.TransitionDrawable;
import android.os.Build;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.TouchDelegate;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.animation.Interpolator;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * Shared Warm Paper design tokens and native view builders (zero external
 * dependencies).
 */
final class UiKit {
    private UiKit() {
    }

    // ---- Light Warm Paper palette (WCAG AA contrast tokens)
    static final int BG = 0xFFF7F4EE;
    static final int CARD = 0xFFFDFBF7;
    static final int RAISED = 0xFFEFE9DF;
    static final int INPUT_BG = 0xFFF4EFE6;

    static final int INK = 0xFF1F1B16;
    static final int INK_SEC = 0xFF5E554A;
    static final int INK_MUTED = 0xFF665E53;

    static final int HAIRLINE = 0x1A1F1B16;
    static final int HAIRLINE_STRONG = 0x2E1F1B16;

    static final int ACCENT = 0xFF15803D;
    static final int ACCENT_TEXT = 0xFF116631;
    static final int ACCENT_SOFT = 0xFFE7F3EC;
    static final int WARN = 0xFFB45309;
    static final int WARN_TEXT = 0xFF92400E;
    static final int WARN_SOFT = 0xFFFEF3C7;
    static final int DANGER = 0xFFDC2626;
    static final int DANGER_TEXT = 0xFFB91C1C;
    static final int DANGER_SOFT = 0xFFFEE2E2;

    private static final Typeface SANS = Typeface.create("sans-serif", Typeface.NORMAL);
    private static final Typeface SANS_MED = Typeface.create("sans-serif-medium", Typeface.NORMAL);

    // ---- Motion tokens (strong ease-out + subtle spring release)
    static final Interpolator EASE_OUT = new PathInterpolator(0.23f, 1f, 0.32f, 1f);
    static final Interpolator SPRING_RELEASE = new OvershootInterpolator(0.9f);
    static final int DUR_PRESS = 95;
    static final int DUR_FAST = 160;
    static final int DUR_BASE = 220;

    static boolean reducedMotion(Context c) {
        return !ValueAnimator.areAnimatorsEnabled();
    }

    /** Subtle causal haptic tick/confirm fired on the same frame as visual feedback. */
    static void haptic(View v, boolean confirm) {
        if (v == null) return;
        int flag = confirm && Build.VERSION.SDK_INT >= 30
                ? HapticFeedbackConstants.CONFIRM
                : HapticFeedbackConstants.CLOCK_TICK;
        v.performHapticFeedback(flag);
    }

    /** Enables subtle native scroll-edge fade so content breathes under floating chrome. */
    static void polishScroll(ScrollView sv) {
        if (sv == null) return;
        sv.setVerticalFadingEdgeEnabled(true);
        sv.setFadingEdgeLength(dp(sv.getContext(), 14));
        sv.setOverScrollMode(View.OVER_SCROLL_ALWAYS);
    }

    /** Subtle interruptible press scale (0.96 -> 1.0 with slight spring settle) keeping ripples/clicks native. */
    static void attachPressScale(View v) {
        if (v == null) return;
        v.setOnTouchListener((view, ev) -> {
            if (!view.isEnabled() || reducedMotion(view.getContext())) return false;
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                view.animate().cancel();
                view.animate().scaleX(0.96f).scaleY(0.96f)
                        .setDuration(DUR_PRESS).setInterpolator(EASE_OUT).start();
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
                    || action == MotionEvent.ACTION_OUTSIDE) {
                view.animate().cancel();
                view.animate().scaleX(1f).scaleY(1f)
                        .setDuration(DUR_BASE).setInterpolator(SPRING_RELEASE).start();
            }
            return false;
        });
    }

    /** Symmetric slide+fade transition for bottom sticky bars; respects reduced motion and retargets cleanly. */
    static void animateStickyBar(final View v, boolean show) {
        if (v == null) return;
        v.animate().cancel();
        if (reducedMotion(v.getContext())) {
            v.setAlpha(1f);
            v.setTranslationY(0f);
            v.setVisibility(show ? View.VISIBLE : View.GONE);
            return;
        }
        int dy = dp(v.getContext(), 20);
        if (show) {
            if (v.getVisibility() == View.VISIBLE && v.getAlpha() == 1f && v.getTranslationY() == 0f) return;
            if (v.getVisibility() != View.VISIBLE) {
                v.setAlpha(0f);
                v.setTranslationY(dy);
                v.setVisibility(View.VISIBLE);
            }
            v.animate().alpha(1f).translationY(0f)
                    .setDuration(DUR_BASE).setInterpolator(EASE_OUT).withEndAction(null).start();
        } else {
            if (v.getVisibility() == View.GONE) return;
            v.animate().alpha(0f).translationY(dy)
                    .setDuration(DUR_FAST).setInterpolator(EASE_OUT)
                    .withEndAction(() -> {
                        v.setVisibility(View.GONE);
                        v.setAlpha(1f);
                        v.setTranslationY(0f);
                    }).start();
        }
    }

    static int dp(Context c, int v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static int icon(Context c, String name) {
        return c.getResources().getIdentifier(name, "drawable", c.getPackageName());
    }

    static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    static LinearLayout.LayoutParams lpMargins(Context c, int w, int h, int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(dp(c, l), dp(c, t), dp(c, r), dp(c, b));
        return p;
    }

    static GradientDrawable roundRect(int fill, int strokeColor, int strokePx, int radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radiusPx);
        if (strokePx > 0 && strokeColor != 0)
            d.setStroke(strokePx, strokeColor);
        return d;
    }

    static Drawable rippleRound(int fill, int strokeColor, int strokePx, int radiusPx, int rippleColor) {
        GradientDrawable content = roundRect(fill, strokeColor, strokePx, radiusPx);
        GradientDrawable mask = roundRect(0xFFFFFFFF, 0, 0, radiusPx);
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask);
    }

    static void styleText(TextView v, float sp, int color, boolean medium) {
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        v.setTextColor(color);
        v.setTypeface(medium ? SANS_MED : SANS);
        // Optical typography: tighter tracking on large headings, slight breathing room on micro-labels
        if (sp >= 24f) {
            v.setLetterSpacing(-0.025f);
            v.setLineSpacing(0f, 1.08f);
        } else if (sp >= 19f) {
            v.setLetterSpacing(-0.015f);
            v.setLineSpacing(0f, 1.12f);
        } else if (sp <= 12f) {
            v.setLetterSpacing(0.01f);
        } else {
            v.setLetterSpacing(0f);
            v.setLineSpacing(0f, 1.16f);
        }
    }

    static void makeMono(TextView v) {
        v.setTypeface(Typeface.MONOSPACE);
        v.setFontFeatureSettings("tnum");
    }

    static void makeTabular(TextView v) {
        v.setFontFeatureSettings("tnum");
    }

    static TextView text(Context c, String s, float sp, int color, boolean medium) {
        TextView v = new TextView(c);
        v.setText(s);
        styleText(v, sp, color, medium);
        return v;
    }

    private static final WeakHashMap<View, MultiTouchDelegate> MULTI_DELEGATES = new WeakHashMap<>();

    private static final class MultiTouchDelegate extends TouchDelegate {
        private final List<TouchDelegate> delegates = new ArrayList<>();
        private final List<View> targets = new ArrayList<>();

        MultiTouchDelegate(View parent) {
            super(new Rect(), parent);
        }

        void add(View target, Rect bounds) {
            int idx = targets.indexOf(target);
            TouchDelegate td = new TouchDelegate(bounds, target);
            if (idx >= 0) {
                delegates.set(idx, td);
            } else {
                targets.add(target);
                delegates.add(td);
            }
        }

        @Override
        public boolean onTouchEvent(android.view.MotionEvent event) {
            boolean handled = false;
            for (int i = delegates.size() - 1; i >= 0; i--) {
                if (delegates.get(i).onTouchEvent(event)) {
                    handled = true;
                    break;
                }
            }
            return handled;
        }
    }

    /**
     * Expands small control hit targets to at least 48dp x 48dp inside their
     * parent without clobbering sibling delegates in flow rows.
     */
    static void touchTarget48(final View v) {
        if (v == null)
            return;
        v.post(() -> {
            if (!(v.getParent() instanceof View))
                return;
            View p = (View) v.getParent();
            int minPx = dp(v.getContext(), 48);
            Rect r = new Rect();
            v.getHitRect(r);
            if (r.width() < minPx) {
                int addX = (minPx - r.width() + 1) / 2;
                r.left -= addX;
                r.right += addX;
            }
            if (r.height() < minPx) {
                int addY = (minPx - r.height() + 1) / 2;
                r.top -= addY;
                r.bottom += addY;
            }
            MultiTouchDelegate md = MULTI_DELEGATES.get(p);
            if (md == null) {
                md = new MultiTouchDelegate(p);
                MULTI_DELEGATES.put(p, md);
                p.setTouchDelegate(md);
            }
            md.add(v, r);
        });
    }

    static LinearLayout card(Context c) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(roundRect(CARD, HAIRLINE, dp(c, 1), dp(c, 14)));
        int p = dp(c, 16);
        box.setPadding(p, p, p, p);
        return box;
    }

    static LinearLayout alertCard(Context c, int fillColor, int borderColor, int borderDp) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(roundRect(fillColor, borderColor, dp(c, borderDp), dp(c, 14)));
        int p = dp(c, 16);
        box.setPadding(p, p, p, p);
        return box;
    }

    static LinearLayout innerCard(Context c) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(roundRect(BG, HAIRLINE, dp(c, 1), dp(c, 10)));
        int p = dp(c, 12);
        box.setPadding(p, p, p, p);
        return box;
    }

    static View divider(Context c) {
        View v = new View(c);
        v.setBackgroundColor(HAIRLINE);
        v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(c, 1))));
        return v;
    }

    static View dot(Context c, int color) {
        View v = new View(c);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        v.setBackground(d);
        int sz = dp(c, 6);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(sz, sz);
        p.gravity = Gravity.CENTER_VERTICAL;
        v.setLayoutParams(p);
        return v;
    }

    static LinearLayout statusChip(Context c, String label, int dotColor, int textColor, int bgColor) {
        LinearLayout pill = new LinearLayout(c);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setBackground(roundRect(bgColor, 0, 0, dp(c, 6)));
        pill.setPadding(dp(c, 8), dp(c, 4), dp(c, 8), dp(c, 4));
        if (dotColor != 0) {
            View d = dot(c, dotColor);
            ((LinearLayout.LayoutParams) d.getLayoutParams()).rightMargin = dp(c, 6);
            pill.addView(d);
        }
        TextView t = text(c, label, 12, textColor, true);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        makeTabular(t);
        pill.addView(t);
        return pill;
    }

    static TextView badgeChip(Context c, String label, int textColor, int bgColor) {
        TextView t = text(c, label, 12, textColor, true);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        makeTabular(t);
        t.setBackground(roundRect(bgColor, 0, 0, dp(c, 6)));
        t.setPadding(dp(c, 8), dp(c, 4), dp(c, 8), dp(c, 4));
        return t;
    }

    static TextView monoChip(Context c, String label, int textColor, int bgColor) {
        TextView t = text(c, label, 12, textColor, false);
        makeMono(t);
        t.setBackground(roundRect(bgColor, 0, 0, dp(c, 6)));
        t.setPadding(dp(c, 8), dp(c, 3), dp(c, 8), dp(c, 3));
        return t;
    }

    static Button primaryButton(Context c, String label, View.OnClickListener l) {
        Button b = baseButton(c, label, l, 48);
        b.setTextColor(0xFFFFFFFF);
        b.setBackground(rippleRound(ACCENT, 0, 0, dp(c, 10), 0x29FFFFFF));
        return b;
    }

    static Button secondaryButton(Context c, String label, View.OnClickListener l) {
        return secondaryButton(c, label, l, 44);
    }

    static Button secondaryButton(Context c, String label, View.OnClickListener l, int minHeightDp) {
        Button b = baseButton(c, label, l, minHeightDp);
        b.setTextColor(INK);
        b.setBackground(rippleRound(RAISED, HAIRLINE, dp(c, 1), dp(c, 8), 0x161F1B16));
        return b;
    }

    static Button outlineButton(Context c, String label, View.OnClickListener l, int minHeightDp) {
        Button b = baseButton(c, label, l, minHeightDp);
        b.setTextColor(INK);
        b.setBackground(rippleRound(CARD, HAIRLINE_STRONG, dp(c, 1), dp(c, 8), 0x141F1B16));
        return b;
    }

    static Button dangerButton(Context c, String label, View.OnClickListener l) {
        Button b = baseButton(c, label, l, 44);
        b.setTextColor(DANGER_TEXT);
        b.setBackground(rippleRound(CARD, 0x33DC2626, dp(c, 1), dp(c, 10), 0x14DC2626));
        return b;
    }

    private static Button baseButton(Context c, String label, View.OnClickListener l, int minHeightDp) {
        Button b = new Button(c);
        b.setText(label);
        b.setAllCaps(false);
        b.setStateListAnimator(null);
        b.setElevation(0);
        styleText(b, 13.5f, INK, true);
        int mh = dp(c, minHeightDp);
        b.setMinHeight(mh);
        b.setMinimumHeight(mh);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(dp(c, 14), dp(c, 8), dp(c, 14), dp(c, 8));
        b.setMaxLines(2);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setOnClickListener(l);
        attachPressScale(b);
        if (minHeightDp < 48)
            touchTarget48(b);
        return b;
    }

    static Button pillButton(Context c, String label, boolean selected, int activeTint,
            int activeText, int softBg, View.OnClickListener l) {
        Button b = baseButton(c, label, l, 36);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        b.setPadding(dp(c, 12), dp(c, 6), dp(c, 12), dp(c, 6));
        if (selected) {
            b.setTextColor(activeText);
            b.setBackground(rippleRound(softBg, activeTint, dp(c, 1), dp(c, 999), 0x181F1B16));
        } else {
            b.setTextColor(INK_SEC);
            b.setBackground(rippleRound(CARD, HAIRLINE_STRONG, dp(c, 1), dp(c, 999), 0x141F1B16));
        }
        return b;
    }

    /**
     * Multi-line wrapping horizontal flow container for chips, filters, and quick
     * pills.
     */
    static ViewGroup flowRow(Context c, int hGapDp, int vGapDp) {
        final int hGap = dp(c, hGapDp);
        final int vGap = dp(c, vGapDp);
        return new ViewGroup(c) {
            @Override
            protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                int maxW = MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED
                        ? Integer.MAX_VALUE
                        : MeasureSpec.getSize(widthMeasureSpec);
                int padL = getPaddingLeft(), padR = getPaddingRight();
                int padT = getPaddingTop(), padB = getPaddingBottom();
                int avail = Math.max(0, maxW - padL - padR);
                int x = 0, y = 0, rowH = 0, usedW = 0;
                int count = getChildCount();
                for (int i = 0; i < count; i++) {
                    View ch = getChildAt(i);
                    if (ch.getVisibility() == GONE)
                        continue;
                    measureChild(ch,
                            MeasureSpec.makeMeasureSpec(avail,
                                    maxW == Integer.MAX_VALUE ? MeasureSpec.UNSPECIFIED : MeasureSpec.AT_MOST),
                            heightMeasureSpec);
                    int cw = ch.getMeasuredWidth();
                    int chH = ch.getMeasuredHeight();
                    if (x > 0 && x + hGap + cw > avail) {
                        y += rowH + vGap;
                        x = 0;
                        rowH = 0;
                    }
                    if (x > 0)
                        x += hGap;
                    x += cw;
                    rowH = Math.max(rowH, chH);
                    usedW = Math.max(usedW, x);
                }
                int finalW = MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY ? maxW : usedW + padL + padR;
                int finalH = y + rowH + padT + padB;
                setMeasuredDimension(resolveSize(finalW, widthMeasureSpec), resolveSize(finalH, heightMeasureSpec));
            }

            @Override
            protected void onLayout(boolean changed, int l, int t, int r, int b) {
                int padL = getPaddingLeft(), padT = getPaddingTop();
                int avail = Math.max(0, (r - l) - padL - getPaddingRight());
                int x = 0, y = 0, rowH = 0;
                int count = getChildCount();
                for (int i = 0; i < count; i++) {
                    View ch = getChildAt(i);
                    if (ch.getVisibility() == GONE)
                        continue;
                    int cw = ch.getMeasuredWidth();
                    int chH = ch.getMeasuredHeight();
                    if (x > 0 && x + hGap + cw > avail) {
                        y += rowH + vGap;
                        x = 0;
                        rowH = 0;
                    }
                    if (x > 0)
                        x += hGap;
                    ch.layout(padL + x, padT + y, padL + x + cw, padT + y + chH);
                    x += cw;
                    rowH = Math.max(rowH, chH);
                }
            }
        };
    }

    static EditText field(Context c, String hint, String val, int inputType, int minLines) {
        EditText e = new EditText(c);
        e.setHint(hint);
        e.setText(val);
        e.setInputType(inputType | (minLines > 1 ? android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE : 0));
        if (minLines > 1) {
            e.setMinLines(minLines);
            e.setGravity(Gravity.TOP | Gravity.START);
        } else {
            e.setMaxLines(1);
            e.setMinHeight(dp(c, 44));
            e.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            e.setImeOptions(EditorInfo.IME_ACTION_DONE);
            e.setOnEditorActionListener((v, actionId, event) -> {
                if (actionId == EditorInfo.IME_ACTION_DONE
                        || actionId == EditorInfo.IME_ACTION_SEARCH
                        || actionId == EditorInfo.IME_ACTION_SEND) {
                    hideKeyboardFromView(v);
                    return true;
                }
                return false;
            });
        }
        styleText(e, 14, INK, false);
        e.setHintTextColor(INK_MUTED);
        e.setPadding(dp(c, 12), dp(c, 10), dp(c, 12), dp(c, 10));
        final Drawable idle = roundRect(INPUT_BG, HAIRLINE_STRONG, dp(c, 1), dp(c, 10));
        final Drawable focused = roundRect(CARD, ACCENT, dp(c, 2), dp(c, 10));
        final TransitionDrawable td = new TransitionDrawable(new Drawable[]{idle, focused});
        td.setCrossFadeEnabled(false);
        e.setBackground(td);
        e.setOnFocusChangeListener((v, has) -> {
            if (reducedMotion(v.getContext())) {
                v.setBackground(has ? focused : idle);
            } else {
                v.setBackground(td);
                if (has) td.startTransition(120);
                else td.reverseTransition(120);
            }
        });
        return e;
    }

    static LinearLayout searchField(Context c, String hint, final Consumer<String> onQueryChanged) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setBackground(roundRect(INPUT_BG, HAIRLINE_STRONG, dp(c, 1), dp(c, 12)));
        box.setPadding(dp(c, 12), dp(c, 2), dp(c, 4), dp(c, 2));

        final EditText et = new EditText(c);
        et.setHint(hint);
        styleText(et, 14, INK, false);
        et.setHintTextColor(INK_MUTED);
        et.setBackground(null);
        et.setSingleLine(true);
        et.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        et.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                hideKeyboardFromView(v);
                return true;
            }
            return false;
        });
        et.setMinHeight(dp(c, 44));
        box.addView(et, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        final ImageButton clearBtn = new ImageButton(c);
        clearBtn.setImageResource(icon(c, "ic_close"));
        clearBtn.setColorFilter(INK_MUTED);
        clearBtn.setContentDescription("Clear search");
        clearBtn.setBackground(rippleRound(0x00000000, 0, 0, dp(c, 8), 0x141F1B16));
        clearBtn.setVisibility(View.GONE);
        clearBtn.setOnClickListener(v -> et.setText(""));
        box.addView(clearBtn, new LinearLayout.LayoutParams(dp(c, 36), dp(c, 36)));
        touchTarget48(clearBtn);

        et.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                String q = s == null ? "" : s.toString();
                clearBtn.setVisibility(q.isEmpty() ? View.GONE : View.VISIBLE);
                if (onQueryChanged != null)
                    onQueryChanged.accept(q);
            }
        });
        return box;
    }

    static Switch styledSwitch(Context c, boolean checked) {
        Switch s = new Switch(c);
        s.setShowText(false);
        s.setText("");
        s.setChecked(checked);
        int[][] states = new int[][] { new int[] { android.R.attr.state_checked }, new int[] {} };
        s.setThumbTintList(new ColorStateList(states, new int[] { CARD, CARD }));
        s.setTrackTintList(new ColorStateList(states, new int[] { ACCENT, 0xFFCCC4B8 }));
        return s;
    }

    static Switch switchRow(ViewGroup parent, Context c, String title, String subtitle, boolean checked,
            final Consumer<Boolean> onChange) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(c, 48));
        row.setPadding(dp(c, 4), dp(c, 8), dp(c, 4), dp(c, 8));
        row.setBackground(rippleRound(0x00000000, 0, 0, dp(c, 8), 0x101F1B16));

        LinearLayout texts = new LinearLayout(c);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(text(c, title, 14, INK, false));
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView sub = text(c, subtitle, 12.5f, INK_MUTED, false);
            sub.setPadding(0, dp(c, 2), 0, 0);
            texts.addView(sub);
        }
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        tlp.rightMargin = dp(c, 12);
        row.addView(texts, tlp);

        final Switch s = styledSwitch(c, checked);
        s.setOnCheckedChangeListener((v, isChecked) -> {
            haptic(v, false);
            if (onChange != null)
                onChange.accept(isChecked);
        });
        row.addView(s);
        row.setOnClickListener(v -> s.toggle());
        parent.addView(row);
        return s;
    }

    static LinearLayout topBar(final Activity act, String title, View rightAction, boolean showBack) {
        LinearLayout bar = new LinearLayout(act);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setBackgroundColor(BG);

        LinearLayout inner = new LinearLayout(act);
        inner.setOrientation(LinearLayout.HORIZONTAL);
        inner.setGravity(Gravity.CENTER_VERTICAL);
        inner.setMinimumHeight(dp(act, 56));
        inner.setPadding(dp(act, 16), dp(act, 8), dp(act, 16), dp(act, 8));

        if (showBack) {
            ImageButton back = new ImageButton(act);
            back.setImageResource(icon(act, "ic_back"));
            back.setScaleType(ImageView.ScaleType.CENTER);
            back.setPadding(0, 0, 0, 0);
            back.setContentDescription("Back");
            back.setBackground(rippleRound(0x00000000, 0, 0, dp(act, 8), 0x141F1B16));
            int sz = dp(act, 40);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(sz, sz);
            blp.rightMargin = dp(act, 8);
            back.setLayoutParams(blp);
            back.setOnClickListener(v -> act.finish());
            inner.addView(back);
            touchTarget48(back);
        } else {
            ImageView mark = new ImageView(act);
            mark.setImageResource(icon(act, "ic_brand_mark"));
            int sz = dp(act, 24);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(sz, sz);
            mlp.rightMargin = dp(act, 10);
            mark.setLayoutParams(mlp);
            inner.addView(mark);
        }

        TextView ttl = text(act, title, 19, INK, true);
        inner.addView(ttl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (rightAction != null)
            inner.addView(rightAction);

        bar.addView(inner);
        bar.addView(divider(act));
        return bar;
    }

    /**
     * Wraps tab ScrollViews in a centered max-640dp column on tablets / landscape
     * displays.
     */
    static View maxWidthContainer(Context c, View child) {
        int swDp = c.getResources().getConfiguration().screenWidthDp;
        if (swDp < 640)
            return child;
        FrameLayout wrap = new FrameLayout(c);
        wrap.setBackgroundColor(BG);
        FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(dp(c, 640), ViewGroup.LayoutParams.MATCH_PARENT);
        flp.gravity = Gravity.CENTER_HORIZONTAL;
        wrap.addView(child, flp);
        return wrap;
    }

    /**
     * Persistent sticky save bar rendered at bottom when Tab 3 / Tab 4 has
     * unpersisted edits.
     */
    static LinearLayout stickySaveBar(Context c, String label, Runnable onDiscard, Runnable onSave) {
        LinearLayout bar = new LinearLayout(c);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setBackgroundColor(CARD);
        bar.addView(divider(c));

        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(c, 16), dp(c, 10), dp(c, 16), dp(c, 10));

        TextView tv = text(c, label, 13.5f, WARN_TEXT, true);
        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        Button discard = outlineButton(c, "Discard", v -> {
            if (onDiscard != null)
                onDiscard.run();
        }, 40);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.rightMargin = dp(c, 8);
        row.addView(discard, dlp);

        Button save = primaryButton(c, "Save", v -> {
            if (onSave != null)
                onSave.run();
        });
        save.setMinHeight(dp(c, 40));
        save.setMinimumHeight(dp(c, 40));
        touchTarget48(save);
        row.addView(save);

        bar.addView(row);
        return bar;
    }

    /**
     * Pure-UiKit 4-tab bottom navigation with Home pending queue badge & dirty dots
     * on Settings tabs.
     */
    static LinearLayout bottomNav(Context c, String[] labels, String[] iconNames, int activeIdx,
            int pendingCount, boolean[] dirtyTabs, final IntConsumer onSelect) {
        LinearLayout bar = new LinearLayout(c);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setBackgroundColor(CARD);
        bar.setClipChildren(false);
        bar.setClipToPadding(false);
        bar.addView(divider(c));

        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(c, 4), dp(c, 4), dp(c, 4), dp(c, 5));
        row.setClipChildren(false);
        row.setClipToPadding(false);

        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            LinearLayout item = new LinearLayout(c);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setMinimumHeight(dp(c, 48));
            item.setPadding(dp(c, 2), dp(c, 3), dp(c, 2), dp(c, 2));
            item.setClipChildren(false);
            item.setClipToPadding(false);
            item.setBackground(rippleRound(0x00000000, 0, 0, dp(c, 12), 0x1415803D));

            FrameLayout iconWrap = new FrameLayout(c);
            iconWrap.setClipChildren(false);
            iconWrap.setClipToPadding(false);

            ImageView iv = new ImageView(c);
            int res = icon(c, iconNames[i]);
            if (res != 0)
                iv.setImageResource(res);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            FrameLayout.LayoutParams ivLp = new FrameLayout.LayoutParams(dp(c, 20), dp(c, 20));
            ivLp.gravity = Gravity.CENTER;
            iconWrap.addView(iv, ivLp);

            LinearLayout.LayoutParams iwLp = new LinearLayout.LayoutParams(dp(c, 52), dp(c, 26));
            iwLp.gravity = Gravity.CENTER_HORIZONTAL;
            item.addView(iconWrap, iwLp);

            TextView tv = text(c, labels[i], 11.5f, INK_SEC, false);
            tv.setGravity(Gravity.CENTER);
            tv.setIncludeFontPadding(false);
            tv.setSingleLine(true);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.gravity = Gravity.CENTER_HORIZONTAL;
            tlp.topMargin = dp(c, 3);
            item.addView(tv, tlp);

            item.setOnClickListener(v -> {
                haptic(v, false);
                if (onSelect != null)
                    onSelect.accept(idx);
            });
            attachPressScale(item);
            LinearLayout.LayoutParams itemLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            itemLp.gravity = Gravity.CENTER_VERTICAL;
            row.addView(item, itemLp);
        }

        bar.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        updateBottomNav(bar, labels, activeIdx, pendingCount, dirtyTabs);
        return bar;
    }

    /** Updates bottomNav active highlight, badge, dirty dots, and TalkBack labels in-place without dropping focus/ripples. */
    static void updateBottomNav(LinearLayout bar, String[] labels, int activeIdx,
                                int pendingCount, boolean[] dirtyTabs) {
        if (bar == null || bar.getChildCount() < 2 || !(bar.getChildAt(1) instanceof LinearLayout)) return;
        Context c = bar.getContext();
        LinearLayout row = (LinearLayout) bar.getChildAt(1);
        for (int i = 0; i < labels.length && i < row.getChildCount(); i++) {
            boolean active = i == activeIdx;
            boolean hasDirty = dirtyTabs != null && i < dirtyTabs.length && dirtyTabs[i];
            LinearLayout item = (LinearLayout) row.getChildAt(i);
            FrameLayout iconWrap = (FrameLayout) item.getChildAt(0);
            TextView tv = (TextView) item.getChildAt(1);
            iconWrap.setBackground(active ? roundRect(ACCENT_SOFT, 0, 0, dp(c, 13)) : null);
            ImageView iv = (ImageView) iconWrap.getChildAt(0);
            iv.setColorFilter(active ? ACCENT_TEXT : INK_MUTED);
            while (iconWrap.getChildCount() > 1) iconWrap.removeViewAt(1);
            if (i == 0 && pendingCount > 0) {
                TextView badge = text(c, pendingCount > 9 ? "9+" : String.valueOf(pendingCount), 10f, 0xFFFFFFFF, true);
                makeTabular(badge);
                badge.setIncludeFontPadding(false);
                badge.setBackground(roundRect(DANGER, CARD, Math.max(1, dp(c, 1)), dp(c, 999)));
                badge.setPadding(dp(c, 5), dp(c, 1), dp(c, 5), dp(c, 1));
                FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                blp.gravity = Gravity.TOP | Gravity.END;
                blp.topMargin = -dp(c, 2);
                blp.rightMargin = dp(c, 4);
                iconWrap.addView(badge, blp);
            } else if (hasDirty) {
                View d = dot(c, WARN);
                GradientDrawable gd = new GradientDrawable();
                gd.setShape(GradientDrawable.OVAL);
                gd.setColor(WARN);
                gd.setStroke(Math.max(1, dp(c, 1)), CARD);
                d.setBackground(gd);
                FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(dp(c, 9), dp(c, 9));
                dlp.gravity = Gravity.TOP | Gravity.END;
                dlp.topMargin = 0;
                dlp.rightMargin = dp(c, 8);
                iconWrap.addView(d, dlp);
            }
            tv.setTextColor(active ? ACCENT_TEXT : INK_SEC);
            tv.setTypeface(active ? SANS_MED : SANS);
            item.setSelected(active);
            item.setContentDescription(labels[i]
                    + (i == 0 && pendingCount > 0 ? ", " + pendingCount + " pending" : "")
                    + (hasDirty ? ", unsaved changes" : ""));
        }
    }

    static void hideKeyboard(Activity act) {
        if (act == null || act.isFinishing() || act.isDestroyed()) return;
        InputMethodManager imm = act.getSystemService(InputMethodManager.class);
        View focus = act.getCurrentFocus();
        if (focus != null) {
            if (imm != null && focus.getWindowToken() != null) {
                imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
            }
            focus.clearFocus();
        }
        if (act.getWindow() != null) {
            View decor = act.getWindow().getDecorView();
            if (Build.VERSION.SDK_INT >= 30) {
                WindowInsetsController wic = decor.getWindowInsetsController();
                if (wic != null) wic.hide(WindowInsets.Type.ime());
            }
            if (imm != null && decor.getWindowToken() != null) {
                imm.hideSoftInputFromWindow(decor.getWindowToken(), 0);
            }
        }
    }

    static void hideKeyboardFromView(View v) {
        if (v == null) return;
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController wic = v.getWindowInsetsController();
            if (wic != null) wic.hide(WindowInsets.Type.ime());
        }
        InputMethodManager imm = v.getContext().getSystemService(InputMethodManager.class);
        if (imm != null && v.getWindowToken() != null) {
            imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
        }
        v.clearFocus();
    }

    static void installFocusSink(ViewGroup container) {
        if (container == null) return;
        container.setFocusable(true);
        container.setFocusableInTouchMode(true);
        container.setDescendantFocusability(ViewGroup.FOCUS_BEFORE_DESCENDANTS);
    }

    static String relativeTime(long ts, long now) {
        if (ts <= 0)
            return "";
        long diff = Math.max(0L, now - ts);
        long min = diff / 60_000L;
        if (min < 1)
            return "Just now";
        if (min < 60)
            return min + "m ago";
        long hr = min / 60;
        if (hr < 24)
            return hr + "h ago";
        long d = hr / 24;
        return d == 1 ? "Yesterday" : d + "d ago";
    }
}
