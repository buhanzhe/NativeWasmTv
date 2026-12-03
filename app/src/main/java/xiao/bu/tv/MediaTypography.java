package xiao.bu.tv;

import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.MetricAffectingSpan;
import android.text.style.RelativeSizeSpan;

/** Size secondary labels and vertically center the episode number beside the title. */
final class MediaTypography {
    private static final float SUFFIX_SCALE = .58f;
    private static final RelativeSizeSpan SMALL_SUFFIX = new RelativeSizeSpan(SUFFIX_SCALE);
    private static final MetricAffectingSpan CENTERED_EPISODE = new MetricAffectingSpan() {
        @Override public void updateDrawState(TextPaint paint) { resize(paint); }
        @Override public void updateMeasureState(TextPaint paint) { resize(paint); }

        private void resize(TextPaint paint) {
            float titleCenter = (paint.ascent() + paint.descent()) / 2f;
            paint.setTextSize(paint.getTextSize() * SUFFIX_SCALE);
            float episodeCenter = (paint.ascent() + paint.descent()) / 2f;
            paint.baselineShift += Math.round(titleCenter - episodeCenter);
        }
    };

    static boolean hasEpisodeNumber(String title) {
        return title.contains(" · 第 ") && title.endsWith(" 集");
    }

    static CharSequence title(String value) {
        int separator = value.lastIndexOf(" · ");
        if (separator <= 0) return value;
        SpannableString text = new SpannableString(value);
        text.setSpan(hasEpisodeNumber(value) ? CENTERED_EPISODE : SMALL_SUFFIX, separator,
                value.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return text;
    }
}
