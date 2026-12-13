package il.israel.gates;

import android.app.Activity;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Build;
import android.os.CancellationSignal;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyPermanentlyInvalidatedException;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;

/**
 * 🔐 13/12 (הבעלים: "פתיחה ונעילה של הרכב אך ורק בטביעת אצבע שלי מהאפליקציה בפלאפון").
 * מפתח חתימה בשבב המאובטח של הטלפון (AndroidKeyStore), נפתח רק בטביעת אצבע (לא בקוד הטלפון), לכל חתימה מחדש.
 * הוספת טביעת אצבע חדשה לטלפון מבטלת את המפתח (setInvalidatedByBiometricEnrollment) – צריך לחבר מחדש.
 * השרת (dashboard.js carbio / carlock) שומר רק את המפתח הציבורי ומאמת חתימה על אתגר חד-פעמי. בלי ספריות.
 */
final class CarBio {
    private CarBio() {}
    private static final String A = "car_doors";

    private static KeyStore ks() throws Exception { KeyStore k = KeyStore.getInstance("AndroidKeyStore"); k.load(null); return k; }

    /** המפתח הציבורי (נוצר בפעם הראשונה), או "" אם אין בטלפון טביעת אצבע */
    static String publicKey() {
        try {
            KeyStore k = ks();
            if (!k.containsAlias(A)) {
                KeyPairGenerator g = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
                KeyGenParameterSpec.Builder b = new KeyGenParameterSpec.Builder(A, KeyProperties.PURPOSE_SIGN)
                        .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                        .setDigests(KeyProperties.DIGEST_SHA256)
                        .setUserAuthenticationRequired(true)
                        .setInvalidatedByBiometricEnrollment(true);
                if (Build.VERSION.SDK_INT >= 30) b.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG);
                g.initialize(b.build());
                g.generateKeyPair();
            }
            return Base64.encodeToString(k.getCertificate(A).getPublicKey().getEncoded(), Base64.NO_WRAP);
        } catch (Exception e) { return ""; }
    }

    interface Done { void run(String sig, String err); }

    /** חתימה על האתגר מהשרת – רק אחרי טביעת אצבע. sig = base64, או err */
    static void sign(Activity a, String title, String challenge, Done done) {
        if (Build.VERSION.SDK_INT < 28) { done.run("", "הטלפון ישן מדי לטביעת אצבע"); return; }
        Signature s;
        try {
            s = Signature.getInstance("SHA256withECDSA");
            s.initSign((PrivateKey) ks().getKey(A, null));
        } catch (KeyPermanentlyInvalidatedException e) {
            try { ks().deleteEntry(A); } catch (Exception ignored) {}
            done.run("", "changed"); return;
        } catch (Exception e) { done.run("", "nokey"); return; }
        BiometricPrompt.Builder b = new BiometricPrompt.Builder(a).setTitle(title).setSubtitle("רק טביעת אצבע")
                .setNegativeButton("ביטול", a.getMainExecutor(), (d, w) -> done.run("", "cancel"));
        if (Build.VERSION.SDK_INT >= 30) b.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG);
        final Signature sig = s;
        b.build().authenticate(new BiometricPrompt.CryptoObject(sig), new CancellationSignal(), a.getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
            @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult r) {
                try {
                    Signature x = r.getCryptoObject().getSignature();
                    x.update(challenge.getBytes(StandardCharsets.UTF_8));
                    done.run(Base64.encodeToString(x.sign(), Base64.NO_WRAP), "");
                } catch (Exception e) { done.run("", "fail"); }
            }
            @Override public void onAuthenticationError(int code, CharSequence msg) {
                done.run("", code == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED || code == BiometricPrompt.BIOMETRIC_ERROR_CANCELED ? "cancel" : "error:" + msg);
            }
        });
    }
}
