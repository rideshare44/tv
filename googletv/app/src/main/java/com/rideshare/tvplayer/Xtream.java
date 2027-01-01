package com.rideshare.tvplayer;

import android.net.Uri;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** The provider's Xtream API and stream addresses. */
class Xtream {
    final String server, user, pass;

    Xtream(String server, String user, String pass) {
        String s = server.trim().replaceAll("/+$", "");
        if (!s.isEmpty() && !s.contains("://")) s = "http://" + s;
        this.server = s;
        this.user = user.trim();
        this.pass = pass;
    }

    String get(String action, String extra) throws IOException {
        String url = server + "/player_api.php?username=" + Uri.encode(user) + "&password=" + Uri.encode(pass)
                + (action.isEmpty() ? "" : "&action=" + action) + extra;
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        try {
            if (c.getResponseCode() != 200) throw new IOException("Server error " + c.getResponseCode());
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[16384];
                for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
                return new String(out.toByteArray(), StandardCharsets.UTF_8);
            }
        } finally {
            c.disconnect();
        }
    }

    String stream(String kind, String id, String ext) {
        return server + "/" + kind + "/" + Uri.encode(user) + "/" + Uri.encode(pass) + "/" + Uri.encode(id) + "." + ext;
    }
}
