package xiao.bu.tv;

import android.os.Build;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.regex.Pattern;
import java.util.zip.ZipException;

/** Keep DEX paths and exception traces in the log, not on the TV. */
final class JarPluginError {
    private static final String LOGS = "请在网页管理的「系统信息」中查看应用日志";
    private static final Pattern FULL = Pattern.compile("(?i)\\b(?:ENOSPC|no space left on device)\\b");
    private static final Pattern QUOTA = Pattern.compile("(?i)\\b(?:EDQUOT|disk quota exceeded)\\b");
    private static final Pattern READ_ONLY = Pattern.compile("(?i)\\b(?:EROFS|read-only file system)\\b");
    private static final Pattern DENIED = Pattern.compile("(?i)\\b(?:EACCES|permission denied)\\b");
    private JarPluginError() {}

    static String describe(Throwable failure, boolean starting) {
        // A class lookup can hide the actual DEX open error in a suppressed IOException.
        String io = fileError(failure, 0);
        if (io != null) return io;
        Throwable error = failure;
        if (error instanceof InvocationTargetException && error.getCause() != null) error = error.getCause();
        if (error instanceof NoClassDefFoundError || (starting && error instanceof ClassNotFoundException))
            return "无法加载插件依赖的类，请检查插件与系统版本是否兼容";
        if (error instanceof ClassNotFoundException)
            return "无法加载插件入口，" + LOGS;
        if (error instanceof VerifyError || error instanceof ClassFormatError)
            return "系统无法验证插件代码，请更换兼容的插件版本";
        if (error instanceof UnsatisfiedLinkError)
            return "无法加载插件的本地库，请检查插件是否支持设备的处理器架构";
        if (error instanceof ExceptionInInitializerError)
            return "插件初始化出错，" + LOGS;
        if (error instanceof NoSuchMethodException || error instanceof InstantiationException
                || error instanceof IllegalAccessException)
            return "无法创建插件实例，请检查插件入口和版本";
        if (error instanceof IncompatibleClassChangeError || (!starting && error instanceof ClassCastException))
            return "插件接口不匹配，请检查插件和网页电视版本";
        if (error instanceof LinkageError)
            return "系统无法链接插件代码，" + LOGS;
        if (error instanceof SecurityException)
            return "系统拒绝了插件的访问请求，" + LOGS;
        if (!starting && error instanceof ZipException)
            return "无法读取插件压缩包，请重新下载插件";
        String network = networkError(error);
        if (network != null) return network;
        String message = error.getMessage();
        // Preserve the specific user-facing errors from the source parser and downloader.
        if (message != null && !message.isEmpty() && message.length() <= 120
                && message.indexOf('\n') < 0 && message.indexOf('/') < 0
                && message.matches(".*[\\u4e00-\\u9fff].*")) return message;
        return LOGS;
    }

    static boolean canRefresh(Throwable error) {
        if (fileError(error, 0) != null) return false;
        return error instanceof ClassNotFoundException || error instanceof LinkageError
                || error instanceof NoSuchMethodException || error instanceof ClassCastException
                || error instanceof ZipException;
    }

    private static String networkError(Throwable error) {
        String interrupted = null;
        for (int depth = 0; error != null && depth < 8; depth++, error = error.getCause()) {
            if (error instanceof SocketTimeoutException || error instanceof java.io.InterruptedIOException
                    && "timeout".equalsIgnoreCase(error.getMessage()))
                return "插件网络请求超时，请检查网络或切换 GitHub 加速站后重试";
            if (error instanceof UnknownHostException)
                return "无法解析服务器地址，请检查网络和域名";
            if (error instanceof java.net.ConnectException || error instanceof java.net.NoRouteToHostException)
                return "无法连接插件服务器，请检查网络或更换下载地址";
            if (error instanceof javax.net.ssl.SSLException)
                return "插件服务器安全连接失败，请检查设备时间和证书";
            if (error instanceof IOException && error.getMessage() != null
                    && error.getMessage().contains("stream was reset"))
                interrupted = "插件下载连接被重置，请重试或切换 GitHub 加速站";
            else if (error instanceof java.net.SocketException)
                interrupted = "插件网络连接已断开，请检查网络后重试";
        }
        return interrupted;
    }

    private static String fileError(Throwable error, int depth) {
        if (error == null || depth >= 8) return null;
        String message = error.getMessage();
        if (message != null && (error instanceof IOException
                || error.getClass().getName().endsWith(".ErrnoException"))) {
            if (FULL.matcher(message).find())
                return "应用存储空间不足，请清理空间后重试";
            if (QUOTA.matcher(message).find())
                return "应用存储配额已用完，请清理应用缓存后重试";
            if (READ_ONLY.matcher(message).find())
                return "存储目录为只读，无法写入插件缓存";
            if (DENIED.matcher(message).find())
                return "系统拒绝访问，" + LOGS;
        }
        String cause = fileError(error.getCause(), depth + 1);
        if (cause != null || Build.VERSION.SDK_INT < 19 || !(error instanceof ClassNotFoundException)) return cause;
        for (Throwable suppressed : error.getSuppressed()) {
            String detail = fileError(suppressed, depth + 1);
            if (detail != null) return detail;
        }
        return null;
    }
}
