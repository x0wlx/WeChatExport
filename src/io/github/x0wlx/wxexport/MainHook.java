package io.github.x0wlx.wxexport;

import android.app.Application;
import android.app.Instrumentation;
import android.content.Context;
import android.os.Build;
import android.util.Log;

import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.libxposed.api.XposedModule;

/**
 * 模块入口（libxposed 现代 API，API 102）。
 */
public class MainHook extends XposedModule {

    public static final String TAG = "WxExport";
    private static final String WECHAT = "com.tencent.mm";

    private volatile String processName;
    private final AtomicBoolean started = new AtomicBoolean(false);

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        try {
            processName = param.getProcessName();
            log(Log.INFO, TAG, "module loaded in " + processName + ", api=" + getApiVersion()
                    + ", framework=" + getFrameworkName() + " " + getFrameworkVersion());
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        try {
            if (!WECHAT.equals(param.getPackageName())) return;
            if (processName != null && !WECHAT.equals(processName)) return;

            final ClassLoader initCl = param.getClassLoader();
            log(Log.INFO, TAG, "package ready: " + param.getPackageName());

            try {
                FallbackHook.install(this, initCl);
            } catch (Throwable t) {
                log(Log.ERROR, TAG, "early fallback hook failed", t);
            }

            deoptimizeBindApplication();

            boolean hookedAny = false;

            try {
                Class<?> tinkerApp = Class.forName(
                        "com.tencent.tinker.loader.app.TinkerApplication", false, initCl);
                Method onCreate = tinkerApp.getDeclaredMethod("onCreate");
                hook(onCreate).intercept(chain -> {
                    Object self = chain.getThisObject();
                    ClassLoader runtimeCl = resolveCl(self, initCl);
                    ensureFallback(runtimeCl);
                    Object result = chain.proceed();
                    try {
                        if (self instanceof Context) {
                            startOnce((Context) self, resolveCl(self, runtimeCl));
                        }
                    } catch (Throwable t) {
                        log(Log.ERROR, TAG, "start from TinkerApplication failed", t);
                    }
                    return result;
                });
                hookedAny = true;
            } catch (Throwable t) {
                log(Log.WARN, TAG, "hook TinkerApplication.onCreate skipped: " + t);
            }

            try {
                Method target = Instrumentation.class.getDeclaredMethod(
                        "callApplicationOnCreate", Application.class);
                hook(target).intercept(chain -> {
                    Object app = chain.getArg(0);
                    ClassLoader runtimeCl = resolveCl(app, initCl);
                    ensureFallback(runtimeCl);
                    Object result = chain.proceed();
                    try {
                        if (app instanceof Context) {
                            startOnce((Context) app, resolveCl(app, runtimeCl));
                        }
                    } catch (Throwable t) {
                        log(Log.ERROR, TAG, "start from Instrumentation failed", t);
                    }
                    return result;
                });
                hookedAny = true;
            } catch (Throwable t) {
                log(Log.WARN, TAG, "hook Instrumentation.callApplicationOnCreate failed: " + t);
            }

            if (!hookedAny) {
                try {
                    Method om = Application.class.getDeclaredMethod("onCreate");
                    hook(om).intercept(chain -> {
                        Object app = chain.getThisObject();
                        ClassLoader runtimeCl = resolveCl(app, initCl);
                        ensureFallback(runtimeCl);
                        Object result = chain.proceed();
                        try {
                            if (app instanceof Context) {
                                startOnce((Context) app, resolveCl(app, runtimeCl));
                            }
                        } catch (Throwable t2) {
                            log(Log.ERROR, TAG, "start from Application.onCreate failed", t2);
                        }
                        return result;
                    });
                } catch (Throwable t2) {
                    log(Log.ERROR, TAG, "hook Application.onCreate failed: " + t2);
                }
            }
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "onPackageReady failed", t);
        }
    }

    private void deoptimizeBindApplication() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            for (Method m : at.getDeclaredMethods()) {
                if ("handleBindApplication".equals(m.getName())) {
                    deoptimize(m);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private ClassLoader resolveCl(Object appObj, ClassLoader fallback) {
        try {
            if (appObj instanceof Context) {
                ClassLoader c = ((Context) appObj).getClassLoader();
                if (c != null) return c;
            }
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    private void ensureFallback(ClassLoader cl) {
        try {
            FallbackHook.install(this, cl);
        } catch (Throwable ignored) {
        }
    }

    private void startOnce(Context ctx, final ClassLoader cl) {
        String pn = processName;
        try {
            if (Build.VERSION.SDK_INT >= 28 && ctx instanceof Application) {
                String p = ((Application) ctx).getProcessName();
                if (p != null && p.length() > 0) pn = p;
            }
        } catch (Throwable ignored) {
        }
        if (pn != null && !WECHAT.equals(pn)) return;
        if (!started.compareAndSet(false, true)) return;

        final Context app;
        try {
            Context c = ctx.getApplicationContext();
            app = c != null ? c : ctx;
        } catch (Throwable t) {
            started.set(false);
            return;
        }

        final ClassLoader finalCl = resolveCl(app, cl);
        ensureFallback(finalCl);

        Status.attach(app, pn, new Status.Listener() {
            @Override
            public void onExportNow(final long startMs, final long endMs, final boolean wantImages, final List<String> talkers) {
                launchRunner(app, finalCl, true, startMs, endMs, wantImages, talkers);
            }

            @Override
            public void onLoadContacts() {
                Thread t = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        Runner.pushContactsAsync(app, finalCl);
                    }
                }, "wxexport-contacts");
                t.setDaemon(true);
                t.start();
            }
        });
        Status.stage("已挂载", "模块已注入微信，正在连接数据库…");

        launchRunner(app, finalCl, false, 0L, 0L, false, null);
    }

    private void launchRunner(final Context app, final ClassLoader cl, final boolean force,
                              final long startMs, final long endMs, final boolean wantImages,
                              final List<String> filterTalkers) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    new Runner(app, cl, force, startMs, endMs, wantImages, filterTalkers).run();
                } catch (Throwable e) {
                    log(Log.ERROR, TAG, "run failed", e);
                    Status.stage("出错", "导出异常: " + e.getMessage());
                    Runner.bootLogOnly(app, "导出异常: " + Log.getStackTraceString(e));
                }
            }
        }, force ? "wxexport-manual" : "wxexport-auto");
        t.setDaemon(true);
        t.start();
    }
}
