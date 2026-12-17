"""Exercise channel plugin diagnostics without Android or network access."""
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / 'app/src/main/java/xiao/bu/tv'
CHECK = r"""package xiao.bu.tv;
import android.os.Build;
import java.io.*;
import java.lang.reflect.InvocationTargetException;
import java.net.*;
import java.util.zip.ZipException;

class Check {
    static int count;
    static void check(Throwable error, boolean starting, String expected) {
        String actual = JarPluginError.describe(error, starting);
        if (!actual.contains(expected) || actual.contains("DexPathList") || actual.contains("/data/")
                || (actual.contains("空间不足") && !expected.contains("空间不足")))
            throw new AssertionError(error + " -> " + actual + ", expected " + expected);
        count++;
    }

    public static void main(String[] args) {
        ClassNotFoundException missing = new ClassNotFoundException("DexPathList[/data/app/private.jar]");
        for (int sdk : new int[]{15, 19, 25, 34}) {
            Build.VERSION.SDK_INT = sdk;
            check(missing, false, "无法加载插件入口");
            check(missing, true, "依赖");
            check(new NoClassDefFoundError("private.Class"), false, "依赖");
            check(new VerifyError("bad dex"), false, "验证插件代码");
            check(new NoSuchMethodError("hidden.method"), true, "接口不匹配");
            check(new NoSuchMethodException("hidden.method"), false, "创建插件实例");
            check(new UnsatisfiedLinkError("/data/app/lib.so"), true, "本地库");
            check(new InvocationTargetException(new ExceptionInInitializerError()), true, "初始化");
            check(new InvocationTargetException(new IllegalArgumentException("请更新 nTv 宿主")), true, "请更新 nTv 宿主");
            check(new IOException("无法创建插件缓存目录，请检查应用存储是否可写"), false, "缓存目录");
            check(new IOException("官方插件下载失败，HTTP 404"), false, "HTTP 404");
            check(new IOException("校验值不匹配"), false, "校验值不匹配");
            check(new IOException("write failed: ENOSPC (No space left on device)"), false, "空间不足");
            check(new ClassNotFoundException("entry", new IOException("No space left on device")), false, "空间不足");
            check(new IOException("invalid enospcToken"), false, "应用日志");
            check(new IOException("write failed: EDQUOT"), false, "配额");
            check(new IOException("open failed: EROFS"), false, "只读");
            check(new FileNotFoundException("/data/app/x.jar: EACCES"), false, "拒绝访问");
            check(new SecurityException("blocked"), false, "拒绝");
            check(new ZipException("missing END"), false, "压缩包");
            check(new SocketTimeoutException(), false, "超时");
            check(new UnknownHostException(), false, "域名");
            check(new IOException("官方插件下载失败", new SocketTimeoutException("timeout")), false, "超时");
            check(new IOException("stream was reset: PROTOCOL_ERROR"), false, "重置");
            check(new IOException("下载失败", new IOException("stream was reset: CANCEL")), false, "重置");
            check(new IOException("下载失败", new ConnectException("private address")), false, "无法连接");
            check(new javax.net.ssl.SSLHandshakeException("bad chain"), false, "安全连接");
            if (!JarPluginError.canRefresh(missing)
                    || !JarPluginError.canRefresh(new VerifyError())
                    || JarPluginError.canRefresh(new ClassNotFoundException("entry", new IOException("ENOSPC")))
                    || JarPluginError.canRefresh(new IOException("无法创建插件缓存目录")))
                throw new AssertionError("wrong recovery path");
            check(new RuntimeException("错误 /data/private"), true, "应用日志");
            check(new RuntimeException(), true, "应用日志");
            ClassNotFoundException hidden = new ClassNotFoundException();
            hidden.addSuppressed(new IOException("open failed: ENOSPC"));
            check(hidden, false, sdk >= 19 ? "空间不足" : "插件入口");
        }
        System.out.println("PASS " + count + " plugin failure message checks");
    }
}
"""
with tempfile.TemporaryDirectory() as tmp:
    folder = Path(tmp)
    (folder / 'Build.java').write_text(
        'package android.os; public class Build { public static class VERSION {public static int SDK_INT;} }',
        encoding='utf-8')
    (folder / 'Check.java').write_text(CHECK, encoding='utf-8')
    subprocess.run(['javac', '-encoding', 'UTF-8', '-d', tmp, str(SRC / 'JarPluginError.java'),
                    str(folder / 'Check.java'), str(folder / 'Build.java')], check=True)
    subprocess.run(['java', '-cp', tmp, 'xiao.bu.tv.Check'], check=True)
