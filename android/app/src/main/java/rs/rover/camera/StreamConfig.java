package rs.rover.camera;

import java.net.URI;
import java.net.URISyntaxException;

import okhttp3.HttpUrl;

final class StreamConfig {
    final HttpUrl origin;
    final String key;

    private StreamConfig(HttpUrl origin, String key) {
        this.origin = origin;
        this.key = key;
    }

    static StreamConfig parse(String address, String key) {
        URI uri;
        try {
            uri = new URI(address.trim());
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Proveri adresu servera.");
        }
        String path = uri.getRawPath();
        HttpUrl url = HttpUrl.parse(uri.toString());
        if (url == null || uri.getHost() == null || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null
                || !("".equals(path) || "/".equals(path))) {
            throw new IllegalArgumentException("Unesi punu adresu servera, npr. http://192.168.1.10:8080.");
        }
        if (!url.isHttps() && !privateAddress(uri.getHost())) {
            throw new IllegalArgumentException("Za server van lokalne mreže koristi HTTPS adresu.");
        }
        String trimmedKey = key.trim();
        if (!trimmedKey.matches("[A-Za-z0-9_-]{16,128}")) {
            throw new IllegalArgumentException("Unesi ključ za slanje iz konzole servera.");
        }
        return new StreamConfig(url, trimmedKey);
    }

    private static boolean privateAddress(String host) {
        if (host.equalsIgnoreCase("localhost") || host.equals("[::1]")) return true;
        if (!host.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) return false;
        String[] octets = host.split("\\.");
        for (String octet : octets) {
            if (Integer.parseInt(octet) > 255 || (octet.length() > 1 && octet.startsWith("0"))) return false;
        }
        int a = Integer.parseInt(octets[0]);
        int b = Integer.parseInt(octets[1]);
        return a == 10 || a == 127 || (a == 172 && b >= 16 && b <= 31) || (a == 192 && b == 168);
    }
}
