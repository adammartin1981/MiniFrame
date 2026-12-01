package com.fireframe.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

final class NasWallpapers {

    static final String NAS = "nas";

    private static final String HOST = "192.168.0.8";
    private static final int API_PORT = 5001;
    private static final int DAV_PORT = 5006;
    private static final String FOLDER = "/wallpapers";
    private static final String KEY_ALIAS = "FireFrameNasPassword";
    private static final String PREFS = "fireframe_nas";

    // SHA-256 fingerprint of the Synology certificate verified during setup.
    private static final String CERT_PIN =
            "E5E5E89236E5CCC487F7C980D969E9522D53A221532757104E499F0861B2BD8D";

    static final class Item {
        final String name;
        final String path;

        Item(String name, String path) {
            this.name = name;
            this.path = path;
        }
    }

    private NasWallpapers() {}

    static void saveCredentials(Context context, String username, String password)
            throws Exception {
        SecretKey key = getKey();
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key);

        byte[] encrypted = cipher.doFinal(password.getBytes("UTF-8"));
        byte[] iv = cipher.getIV();
        byte[] stored = new byte[1 + iv.length + encrypted.length];

        stored[0] = (byte) iv.length;
        System.arraycopy(iv, 0, stored, 1, iv.length);
        System.arraycopy(encrypted, 0, stored, 1 + iv.length, encrypted.length);

        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        prefs.edit()
                .putString("username", username)
                .putString("password", Base64.encodeToString(stored, Base64.NO_WRAP))
                .apply();
    }

    static String username(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString("username", "wallpaper");
    }

    private static String password(Context context) throws Exception {
        SharedPreferences prefs =
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String encoded = prefs.getString("password", null);
        if (encoded == null) return null;

        byte[] stored = Base64.decode(encoded, Base64.NO_WRAP);
        int ivLength = stored[0] & 255;
        if (ivLength < 1 || stored.length <= 1 + ivLength)
            throw new Exception("Stored NAS password is invalid");

        byte[] iv = new byte[ivLength];
        byte[] encrypted = new byte[stored.length - 1 - ivLength];

        System.arraycopy(stored, 1, iv, 0, ivLength);
        System.arraycopy(stored, 1 + ivLength, encrypted, 0, encrypted.length);

        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, getKey(), new GCMParameterSpec(128, iv));
        return new String(cipher.doFinal(encrypted), "UTF-8");
    }

    static boolean hasCredentials(Context context) {
        return passwordExists(context);
    }

    private static boolean passwordExists(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .contains("password");
    }

    private static SecretKey getKey() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);

        if (store.containsAlias(KEY_ALIAS))
            return (SecretKey) store.getKey(KEY_ALIAS, null);

        KeyGenerator generator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");

        generator.init(new KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());

        return generator.generateKey();
    }

    private static SSLContext sslContext() throws Exception {
        final X509TrustManager pinned = new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) {}

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType)
                    throws CertificateException {
                if (chain == null || chain.length == 0)
                    throw new CertificateException("No NAS certificate");

                try {
                    chain[0].checkValidity();
                    byte[] digest = MessageDigest.getInstance("SHA-256")
                            .digest(chain[0].getEncoded());

                    StringBuilder hex = new StringBuilder();
                    for (byte b : digest)
                        hex.append(String.format("%02X", b & 255));

                    if (!CERT_PIN.equals(hex.toString()))
                        throw new CertificateException("NAS certificate has changed");
                } catch (CertificateException e) {
                    throw e;
                } catch (Exception e) {
                    throw new CertificateException(e);
                }
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        };

        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(null, new TrustManager[]{pinned}, null);
        return ssl;
    }

    private static HttpsURLConnection connect(String address) throws Exception {
        HttpsURLConnection connection =
                (HttpsURLConnection) new URL(address).openConnection();

        connection.setSSLSocketFactory(sslContext().getSocketFactory());

        // The NAS certificate is pinned above; its certificate name is "synology",
        // not its fixed LAN IP address.
        connection.setHostnameVerifier(new HostnameVerifier() {
            @Override
            public boolean verify(String hostname, javax.net.ssl.SSLSession session) {
                return HOST.equals(hostname);
            }
        });

        connection.setConnectTimeout(10000);
        connection.setReadTimeout(20000);
        return connection;
    }

    private static String enc(String value) throws Exception {
        return URLEncoder.encode(value, "UTF-8");
    }

    private static String apiUrl(String query) {
        return "https://" + HOST + ":" + API_PORT + "/webapi/entry.cgi?" + query;
    }

    private static JSONObject apiJson(String query) throws Exception {
        HttpsURLConnection connection = connect(apiUrl(query));
        try {
            InputStream in = connection.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
            in.close();

            JSONObject result = new JSONObject(out.toString("UTF-8"));
            if (!result.optBoolean("success", false))
                throw new Exception("Synology API error: " + result.optString("error"));
            return result;
        } finally {
            connection.disconnect();
        }
    }

    private static String login(Context context) throws Exception {
        String pass = password(context);
        if (pass == null) throw new Exception("NAS password has not been set");

        String query = "api=SYNO.API.Auth&version=7&method=login"
                + "&account=" + enc(username(context))
                + "&passwd=" + enc(pass)
                + "&session=FileStation&format=sid";

        JSONObject result = apiJson(query);
        String sid = result.getJSONObject("data").optString("sid");
        if (sid.length() == 0) throw new Exception("NAS did not return a session");
        return sid;
    }

    private static void logout(String sid) {
        try {
            apiJson("api=SYNO.API.Auth&version=7&method=logout"
                    + "&session=FileStation&_sid=" + enc(sid));
        } catch (Exception ignored) {}
    }

    static List<Item> listImages(Context context) throws Exception {
        String sid = login(context);
        try {
            String query = "api=SYNO.FileStation.List&version=2&method=list"
                    + "&folder_path=" + enc(FOLDER)
                    + "&additional=" + enc("[\"size\",\"type\"]")
                    + "&_sid=" + enc(sid);

            JSONObject result = apiJson(query);
            JSONArray files = result.getJSONObject("data").getJSONArray("files");
            List<Item> items = new ArrayList<>();

            for (int i = 0; i < files.length(); i++) {
                JSONObject file = files.getJSONObject(i);
                if (file.optBoolean("isdir", false)) continue;

                String name = file.optString("name");
                String lower = name.toLowerCase();

                if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")
                        || lower.endsWith(".png") || lower.endsWith(".bmp")
                        || lower.endsWith(".webp")) {
                    items.add(new Item(name, file.optString("path")));
                }
            }

            Collections.sort(items, new Comparator<Item>() {
                @Override
                public int compare(Item a, Item b) {
                    return a.name.compareToIgnoreCase(b.name);
                }
            });

            return items;
        } finally {
            logout(sid);
        }
    }

    static Bitmap thumbnail(Context context, Item item) throws Exception {
        String sid = login(context);
        try {
            String query = "api=SYNO.FileStation.Thumb&version=2&method=get"
                    + "&path=" + enc(JSONObject.quote(item.path))
                    + "&size=small&_sid=" + enc(sid);

            HttpsURLConnection connection = connect(apiUrl(query));
            try {
                InputStream in = connection.getInputStream();
                Bitmap bitmap = BitmapFactory.decodeStream(in);
                in.close();
                if (bitmap == null) throw new Exception("NAS thumbnail could not be decoded");
                return bitmap;
            } finally {
                connection.disconnect();
            }
        } finally {
            logout(sid);
        }
    }

    static File wallpaperFile(Context context) {
        return new File(context.getFilesDir(), "nas-wallpaper.jpg");
    }


    // Each NAS image gets its own persistent cache entry.
    static File cacheFile(Context context, Item item) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256")
                .digest(item.path.getBytes("UTF-8"));
        StringBuilder name = new StringBuilder();
        for (byte b : hash) name.append(String.format("%02x", b & 255));
        File dir = new File(context.getFilesDir(), "nas-cache");
        if (!dir.exists() && !dir.mkdirs())
            throw new Exception("Couldn't create NAS image cache");
        return new File(dir, name.toString() + ".img");
    }

    static boolean validImage(File file) {
        if (file == null || !file.isFile() || file.length() == 0) return false;
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getAbsolutePath(), options);
        return options.outWidth > 0 && options.outHeight > 0;
    }

    // Download once; subsequent slideshow visits reuse the cached full-resolution image.
    static File downloadCached(Context context, Item item) throws Exception {
        File cached = cacheFile(context, item);
        if (validImage(cached)) return cached;
        downloadToFile(context, item, cached);
        return cached;
    }

    // Keep the picker's existing behaviour: make the selected cached image active.
    static File activateCached(Context context, Item item) throws Exception {
        File cached = downloadCached(context, item);
        File destination = wallpaperFile(context);
        replaceSafely(cached, destination);
        return destination;
    }

    static File downloadSelected(Context context, Item item) throws Exception {
        return activateCached(context, item);
    }

    private static void downloadToFile(Context context, Item item, File destination)
            throws Exception {
        String pass = password(context);
        if (pass == null) throw new Exception("NAS password has not been set");

        String[] segments = item.path.split("/");
        StringBuilder encodedPath = new StringBuilder();
        for (String segment : segments) {
            if (segment.length() == 0) continue;
            encodedPath.append('/').append(enc(segment).replace("+", "%20"));
        }

        HttpsURLConnection connection =
                connect("https://" + HOST + ":" + DAV_PORT + encodedPath);

        String auth = username(context) + ":" + pass;
        connection.setRequestProperty("Authorization",
                "Basic " + Base64.encodeToString(auth.getBytes("UTF-8"), Base64.NO_WRAP));
        connection.setRequestMethod("GET");

        File temporary = new File(destination.getParentFile(),
                destination.getName() + ".download");

        try {
            int status = connection.getResponseCode();
            if (status != 200)
                throw new Exception("NAS download failed (HTTP " + status + ")");

            long length = connection.getContentLengthLong();
            if (length > 50L * 1024L * 1024L)
                throw new Exception("Image is larger than 50 MB");

            try (InputStream in = connection.getInputStream();
                 OutputStream out = new FileOutputStream(temporary)) {
                byte[] buffer = new byte[16384];
                long total = 0;
                for (int count; (count = in.read(buffer)) != -1;) {
                    total += count;
                    if (total > 50L * 1024L * 1024L)
                        throw new Exception("Image is larger than 50 MB");
                    out.write(buffer, 0, count);
                }
                out.flush();
            }

            if (!validImage(temporary))
                throw new Exception("The downloaded file is not a supported image");

            replaceSafely(temporary, destination);
        } catch (Exception e) {
            temporary.delete();
            throw e;
        } finally {
            connection.disconnect();
        }
    }

    // Copy or move through a temporary file; retain the old destination until
    // the replacement is ready, and restore it if the final rename fails.
    private static void replaceSafely(File source, File destination) throws Exception {
        File temporary = new File(destination.getParentFile(),
                destination.getName() + ".new");
        File backup = new File(destination.getParentFile(),
                destination.getName() + ".backup");

        temporary.delete();
        backup.delete();

        try (InputStream in = new java.io.FileInputStream(source);
             OutputStream out = new FileOutputStream(temporary)) {
            byte[] buffer = new byte[16384];
            for (int count; (count = in.read(buffer)) != -1;)
                out.write(buffer, 0, count);
            out.flush();
        }

        if (!validImage(temporary)) {
            temporary.delete();
            throw new Exception("Replacement image failed validation");
        }

        if (destination.exists() && !destination.renameTo(backup)) {
            temporary.delete();
            throw new Exception("Couldn't preserve the previous NAS wallpaper");
        }

        if (!temporary.renameTo(destination)) {
            if (backup.exists()) backup.renameTo(destination);
            temporary.delete();
            throw new Exception("Couldn't activate the new NAS wallpaper");
        }

        backup.delete();
    }
}
