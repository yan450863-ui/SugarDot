import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.util.HexFormat;

/** Uses the existing APK signing key. Passwords are accepted only through the signing environment. */
class EngineUpdateSigner {
    public static void main(String[] args) throws Exception {
        if (args.length != 3) throw new IllegalArgumentException("payload, signature output and certificate SHA-256 required");
        char[] password = env("JIAN_ECOSYSTEM_STORE_PASSWORD").toCharArray();
        var keys = KeyStore.getInstance("JKS");
        try (var input = Files.newInputStream(Path.of(env("JIAN_ECOSYSTEM_KEYSTORE")))) {
            keys.load(input, password);
        }
        String alias = env("JIAN_ECOSYSTEM_KEY_ALIAS");
        var certificate = keys.getCertificate(alias);
        String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded()));
        if (!sha.equals(args[2])) throw new SecurityException("Engine signer differs from the APK certificate");
        var key = (PrivateKey) keys.getKey(alias, env("JIAN_ECOSYSTEM_KEY_PASSWORD").toCharArray());
        var signature = Signature.getInstance("SHA256withRSA");
        signature.initSign(key);
        signature.update(Files.readAllBytes(Path.of(args[0])));
        Files.write(Path.of(args[1]), signature.sign());
    }

    private static String env(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException("Missing signing variable: " + name);
        return value;
    }
}
