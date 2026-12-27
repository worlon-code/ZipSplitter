package app.zipsplitter;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * The zip passwords that the person asked to keep. Each is locked with a key in the phone's keystore, which never leaves
 * the phone, and the app keeps no backup. Removing the app removes them.
 */
final class Vault {
    private Vault() {}

    private static final String KEY = "zip passwords";

    static final class Saved {
        final String name, password; // name: the zip it was for, or what the person called it
        Saved(String name, String password) { this.name = name; this.password = password; }
    }

    private static SharedPreferences of(Context c) { return c.getSharedPreferences("vault", Context.MODE_PRIVATE); }

    /** Whether saved passwords are tried on a locked zip. */
    static boolean auto(Context c) { return of(c).getBoolean("auto", true); }
    static void auto(Context c, boolean on) { of(c).edit().putBoolean("auto", on).apply(); }

    private static SecretKey key() throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(KEY)) return (SecretKey) store.getKey(KEY, null);
        KeyGenerator make = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        make.init(new KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return make.generateKey();
    }

    /** Those that can still be read, the newest first. */
    static List<Saved> all(Context c) {
        List<Saved> l = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(of(c).getString("all", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                try {
                    Cipher x = Cipher.getInstance("AES/GCM/NoPadding");
                    x.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Base64.decode(o.getString("iv"), Base64.NO_WRAP)));
                    l.add(new Saved(o.getString("name"), new String(x.doFinal(Base64.decode(o.getString("data"), Base64.NO_WRAP)), StandardCharsets.UTF_8)));
                } catch (GeneralSecurityException | IOException | RuntimeException lost) { // the phone's key changed
                    Log.w("ZipSplitter", "A saved password can't be read any more");
                }
            }
        } catch (JSONException e) { /* there are none */ }
        return l;
    }

    /** The passwords to try on a locked zip, or none when the person switched that off. */
    static List<String> toTry(Context c) {
        List<String> l = new ArrayList<>();
        if (auto(c)) for (Saved s : all(c)) l.add(s.password);
        return l;
    }

    /** Keeps a password. One that is kept already only moves to the top, under its new name. False when the phone can't. */
    static boolean add(Context c, String name, String password) {
        List<Saved> l = all(c);
        for (int i = l.size() - 1; i >= 0; i--) if (l.get(i).password.equals(password)) l.remove(i);
        l.add(0, new Saved(name, password));
        return keep(c, l);
    }

    static void remove(Context c, int i) {
        List<Saved> l = all(c);
        if (i < 0 || i >= l.size()) return;
        l.remove(i);
        keep(c, l);
    }

    static void clear(Context c) { of(c).edit().remove("all").apply(); }

    private static boolean keep(Context c, List<Saved> l) {
        try {
            JSONArray a = new JSONArray();
            for (Saved s : l) {
                Cipher x = Cipher.getInstance("AES/GCM/NoPadding");
                x.init(Cipher.ENCRYPT_MODE, key());
                byte[] data = x.doFinal(s.password.getBytes(StandardCharsets.UTF_8));
                a.put(new JSONObject().put("name", s.name).put("iv", Base64.encodeToString(x.getIV(), Base64.NO_WRAP))
                        .put("data", Base64.encodeToString(data, Base64.NO_WRAP)));
            }
            of(c).edit().putString("all", a.toString()).apply();
            return true;
        } catch (GeneralSecurityException | IOException | JSONException | RuntimeException e) {
            Log.w("ZipSplitter", e.getClass().getSimpleName());
            return false;
        }
    }
}
