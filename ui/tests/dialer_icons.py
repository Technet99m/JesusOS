# SPDX-FileCopyrightText: The JesusOS Project
# SPDX-License-Identifier: Apache-2.0
"""Run Dialer's patched call icons against a recording canvas on the host."""

import subprocess
import sys
from pathlib import Path
from xml.etree import ElementTree as ET

dialer = Path(sys.argv[1]) / "java/com/android/dialer"
work = Path(sys.argv[2])
source = dialer / "calllogutils/CallTypeIconsView.java"
android = "{http://schemas.android.com/apk/res/android}"

check = ET.parse(dialer / "app/res/drawable/ic_check_mark_48dp.xml").find("path")
assert check.get(android + "fillColor") == "@color/phone_accent"
for qualifier, mode in (("values", "light"), ("values-night", "dark")):
    palette = ET.parse(dialer / "dialpadview/res" / qualifier / "phone_palette.xml")
    for name, role in (("accent", "primary"), ("muted", "on_surface_variant"), ("error", "error")):
        assert palette.find(f"color[@name='phone_{name}']").text == f"@android:color/system_{role}_{mode}"


# Compile the original view unchanged. Keep these test doubles separate from the
# widget tests, which model a different subset of the Android framework.
def stub(name, body):
    package, _, cls = name.rpartition(".")
    file = work / (name.replace(".", "/") + ".java")
    file.parent.mkdir(parents=True, exist_ok=True)
    file.write_text(f"package {package};\n" + body + "\n", encoding="utf-8")


for name in ("ColorInt", "DrawableRes"):
    stub("androidx.annotation." + name, f"public @interface {name} {{}}")
stub("android.util.AttributeSet", "public interface AttributeSet {}")
stub("android.content.res.Configuration", "public class Configuration {}")
stub("android.util.SparseArray", """
public class SparseArray<T> {
    private final java.util.List<Integer> keys = new java.util.ArrayList<>();
    private final java.util.List<T> values = new java.util.ArrayList<>();
    public int size() { return keys.size(); }
    public int keyAt(int i) { return keys.get(i); }
    public T valueAt(int i) { return values.get(i); }
    public void put(int key, T value) { keys.add(key); values.add(value); }
    public T get(int key) { return keys.contains(key) ? values.get(keys.indexOf(key)) : null; }
}""")
stub("android.provider.CallLog", """
public class CallLog {
    public static class Calls {
        public static final int INCOMING_TYPE=1, OUTGOING_TYPE=2, MISSED_TYPE=3, VOICEMAIL_TYPE=4,
            BLOCKED_TYPE=6, ANSWERED_EXTERNALLY_TYPE=7;
    }
}""")
stub("com.android.dialer.R", """
public class R {
    public static class styleable { public static int CallTypeIconsView, CallTypeIconsView_useLargeIcons; }
    public static class dimen { public static int call_log_icon_margin=2, call_type_icon_size=12; }
    public static class color { public static int phone_accent=1, phone_error=2, phone_muted=3; }
    public static class drawable {
        public static int quantum_ic_call_received_vd_theme_24=1, quantum_ic_call_made_vd_theme_24=2,
            quantum_ic_call_missed_vd_theme_24=3, quantum_ic_voicemail_vd_theme_24=4,
            quantum_ic_block_vd_theme_24=5, quantum_ic_videocam_vd_white_24=6, quantum_ic_hd_vd_theme_24=7,
            quantum_ic_signal_wifi_4_bar_vd_theme_24=8, quantum_ic_language_vd_theme_24=9, quantum_ic_rtt_vd_theme_24=10;
    }
}""")
stub("android.content.res.TypedArray", """
public record TypedArray(boolean large) {
    public boolean getBoolean(int key, boolean fallback) { return large; }
    public void recycle() {}
}""")
stub("android.content.res.Resources", """
public class Resources {
    public int getDimensionPixelSize(int id) { return id; }
    public record Theme(boolean large) {
        public TypedArray obtainStyledAttributes(android.util.AttributeSet a, int s, int x, int y) {
            return new TypedArray(large);
        }
    }
}""")
stub("android.content.Context", """
import android.content.res.Resources;
public class Context {
    public int palette;
    public boolean large;
    public int getColor(int role) { return palette + role; }
    public Resources getResources() { return new Resources(); }
    public Resources.Theme getTheme() { return new Resources.Theme(large); }
}""")
stub("android.view.View", """
public class View {
    public View(android.content.Context c, android.util.AttributeSet a) {}
    protected void setMeasuredDimension(int w, int h) {}
    protected void onMeasure(int w, int h) {}
    protected void onDraw(android.graphics.Canvas canvas) {}
    protected void onConfigurationChanged(android.content.res.Configuration config) {}
    protected void onAttachedToWindow() {}
    public void invalidate() {}
}""")
stub("android.graphics.PorterDuff", "public class PorterDuff { public enum Mode { SRC_IN, MULTIPLY } }")
stub("android.graphics.PorterDuffColorFilter", """
public record PorterDuffColorFilter(int color, PorterDuff.Mode mode) {}""")
stub("android.graphics.Bitmap", """
public class Bitmap {
    public enum Config { ARGB_8888 }
    public int id, w, h;
    public static Bitmap createBitmap(int w, int h, Config config) {
        Bitmap bitmap = new Bitmap(); bitmap.w=w; bitmap.h=h; return bitmap;
    }
}""")
stub("android.graphics.Canvas", """
public class Canvas {
    public final Bitmap bitmap;
    public final java.util.List<String> draws = new java.util.ArrayList<>();
    public Canvas(Bitmap bitmap) { this.bitmap = bitmap; }
    public int getWidth() { return bitmap.w; }
    public int getHeight() { return bitmap.h; }
}""")
stub("android.graphics.drawable.Drawable", """
import android.graphics.*;
public class Drawable {
    private final int id, size;
    private int right;
    private PorterDuffColorFilter filter;
    public Drawable(int id, int size) { this.id=id; this.size=size; }
    public Drawable mutate() { return this; }
    public void setColorFilter(PorterDuffColorFilter filter) { this.filter=filter; }
    public int getIntrinsicWidth() { return size; }
    public int getIntrinsicHeight() { return size; }
    public void setBounds(int l, int t, int r, int b) { right=r; }
    public void draw(Canvas canvas) {
        if (canvas.bitmap != null) { canvas.bitmap.id=id; return; }
        if (filter.mode() != PorterDuff.Mode.SRC_IN) throw new AssertionError(filter);
        canvas.draws.add(id + "/" + filter.color() + "/" + right);
    }
}""")
stub("android.graphics.drawable.BitmapDrawable", """
public class BitmapDrawable extends Drawable {
    public BitmapDrawable(android.content.res.Resources r, android.graphics.Bitmap b) { super(b.id, b.w); }
}""")
stub("androidx.appcompat.content.res.AppCompatResources", """
import android.graphics.drawable.Drawable;
public class AppCompatResources {
    public static Drawable getDrawable(android.content.Context c, int id) { return new Drawable(id, 24); }
}""")
stub("androidx.core.content.res.ResourcesCompat", """
import android.content.res.Resources;
import android.graphics.drawable.Drawable;
public class ResourcesCompat {
    public static Drawable getDrawable(Resources r, int id, Resources.Theme t) { return new Drawable(id, 24); }
}""")
stub("com.android.dialer.calllogutils.IconTest", """
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import java.util.List;
public class IconTest {
    static void expect(CallTypeIconsView row, String... expected) {
        Canvas canvas = new Canvas(null);
        row.onDraw(canvas);
        if (!canvas.draws.equals(List.of(expected))) throw new AssertionError(canvas.draws);
    }
    public static void main(String[] args) {
        Context day = new Context();
        CallTypeIconsView row = new CallTypeIconsView(day);
        row.add(1); row.add(2); row.add(3); row.add(4); row.add(6);
        expect(row, "1/1/12", "2/1/26", "3/2/40", "4/3/54", "5/3/68");
        Context night = new Context();
        night.palette=100;
        CallTypeIconsView other = new CallTypeIconsView(night);
        other.add(3);
        expect(other, "3/102/12");
        expect(row, "1/1/12", "2/1/26", "3/2/40", "4/3/54", "5/3/68");
        day.palette=200;
        row.onConfigurationChanged(new Configuration());
        expect(row, "1/201/12", "2/201/26", "3/202/40", "4/203/54", "5/203/68");
        row.clear();
        row.add(7); row.add(99);
        row.setShowVideo(true); row.setShowHd(true); row.setShowWifi(true);
        row.setShowAssistedDialed(true); row.setShowRtt(true);
        day.palette=300;
        row.onAttachedToWindow();
        expect(row, "1/301/12", "3/302/26", "6/303/40", "7/303/54", "8/303/68", "9/303/82", "10/303/96");
        night.large=true;
        CallTypeIconsView detail = new CallTypeIconsView(night);
        detail.add(3);
        expect(detail, "3/102/24");
        detail.setShowVideo(true);
        expect(detail, "6/103/24");
        night.palette=400;
        detail.onConfigurationChanged(new Configuration());
        expect(detail, "6/403/24");
        detail.setShowVideo(false);
        expect(detail, "3/402/24");
    }
}""")
subprocess.run(["javac", "-d", work, source, *work.rglob("*.java")], check=True)
subprocess.run(["java", "-cp", work, "com.android.dialer.calllogutils.IconTest"], check=True)
print("Dialer selection, call roles, feature icons, row reuse and palette changes passed")
