package xiao.bu.channel.files;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

final class SmbAddress {
    private SmbAddress() {}

    static URI parse(String address) throws URISyntaxException {
        String escaped = address.replace(" ", "%20");
        URI uri = new URI(escaped.endsWith("/") ? escaped : escaped + "/");
        if (!"smb".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getQuery() != null || uri.getFragment() != null || uri.getPort() > 65535
                || uri.getPort() == 0 || uri.getPath().contains("/../")) {
            throw new IllegalArgumentException("请输入 smb://服务器/共享名/，账号密码请填在独立输入框");
        }
        return uri;
    }

    static String server(String address) throws URISyntaxException {
        URI uri = parse(address);
        int port = uri.getPort();
        return uri.getHost().toLowerCase(Locale.US) + ":" + (port < 0 ? 445 : port);
    }
}
