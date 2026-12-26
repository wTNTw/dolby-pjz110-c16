package org.lunaris.dolby.fix;

import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.os.LocaleList;
import java.util.Locale;

/** 让杜比 App 默认以简体中文显示（无论系统语言是什么）。在 Activity / Service 创建时尽早调用。 */
public final class LocaleFix {
    private static final Locale ZH = Locale.SIMPLIFIED_CHINESE;

    private LocaleFix() {}

    private static void fixResources(Resources r) {
        if (r == null) return;
        try {
            Configuration cfg = new Configuration(r.getConfiguration());
            cfg.setLocale(ZH);
            cfg.setLocales(new LocaleList(ZH));
            r.updateConfiguration(cfg, r.getDisplayMetrics());
        } catch (Throwable ignored) {}
    }

    public static void fix(Context c) {
        Locale.setDefault(ZH);
        try {
            LocaleList.setDefault(new LocaleList(ZH));
        } catch (Throwable ignored) {}
        if (c == null) return;
        fixResources(c.getResources());
        try {
            Context app = c.getApplicationContext();
            if (app != null && app != c) fixResources(app.getResources());
        } catch (Throwable ignored) {}
    }
}
