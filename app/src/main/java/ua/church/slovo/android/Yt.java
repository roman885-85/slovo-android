package ua.church.slovo.android;

import android.net.Uri;

/// Посилання YouTube → номер ролика. Правила — як у «Слові» для комп'ютера
/// (YouTubeLink): `watch?v=`, `youtu.be/`, `/live/`, `/shorts/`, `/embed/`, `/v/`.
final class Yt {

    private Yt() { }

    static String id(String link) {
        try {
            Uri u = Uri.parse(link.trim());
            String host = u.getHost() == null ? "" : u.getHost().toLowerCase();
            if (host.startsWith("www.")) host = host.substring(4);
            if (host.startsWith("m.") || host.startsWith("music.")) host = host.substring(host.indexOf('.') + 1);
            java.util.List<String> parts = u.getPathSegments();
            String candidate = null;
            if (host.equals("youtu.be")) {
                candidate = parts.isEmpty() ? null : parts.get(0);
            } else if (host.equals("youtube.com") || host.equals("youtube-nocookie.com")) {
                candidate = u.getQueryParameter("v");
                if (candidate == null && parts.size() >= 2) {
                    String first = parts.get(0).toLowerCase();
                    if (first.equals("live") || first.equals("shorts") || first.equals("embed") || first.equals("v")) candidate = parts.get(1);
                }
            }
            return candidate != null && candidate.matches("[A-Za-z0-9_-]{11}") ? candidate : null;
        } catch (Exception e) {
            return null;
        }
    }

    /// З якої секунди почати: `t=90`, `t=1m30s`, `start=90`.
    static double start(String link) {
        try {
            Uri u = Uri.parse(link.trim());
            String t = u.getQueryParameter("t");
            if (t == null) t = u.getQueryParameter("start");
            if (t == null) return 0;
            if (t.matches("\\d+")) return Integer.parseInt(t);
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?:(\\d+)h)?(?:(\\d+)m)?(?:(\\d+)s)?").matcher(t);
            if (!m.matches()) return 0;
            int h = m.group(1) == null ? 0 : Integer.parseInt(m.group(1));
            int min = m.group(2) == null ? 0 : Integer.parseInt(m.group(2));
            int s = m.group(3) == null ? 0 : Integer.parseInt(m.group(3));
            return h * 3600 + min * 60 + s;
        } catch (Exception e) {
            return 0;
        }
    }
}
