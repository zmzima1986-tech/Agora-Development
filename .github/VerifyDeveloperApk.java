import com.android.apksig.ApkVerifier;
import java.io.File;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.util.HexFormat;
import java.util.List;

/** Fail closed: verify Android signatures, then check the single signing identity. */
class VerifyDeveloperApk {
    private static final String EXPECTED =
        "b0a932cd518d382663842b71bd0990b0eebdb1f258d548e6f2862e45909195a2";

    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            throw new IllegalArgumentException("Expected exactly one APK path");
        }
        ApkVerifier.Result result = new ApkVerifier.Builder(new File(args[0])).build().verify();
        if (!result.isVerified()) {
            throw new IllegalStateException("APK signature verification failed: " + result.getErrors());
        }
        List<X509Certificate> signers = result.getSignerCertificates();
        System.out.println("Verified signer count: " + signers.size());
        for (X509Certificate signer : signers) {
            String actual = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(signer.getEncoded()));
            System.out.println("APK signing certificate SHA-256: " + actual);
        }
        if (signers.size() != 1 || result.isVerifiedUsingV31Scheme()) {
            throw new IllegalStateException("Expected one signer without key rotation");
        }
        String actual = HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(signers.get(0).getEncoded()));
        if (!EXPECTED.equals(actual)) {
            throw new IllegalStateException("Signing identity mismatch: expected " + EXPECTED
                + ", received " + actual);
        }
        System.out.println("Developer signing identity verified.");
    }
}
