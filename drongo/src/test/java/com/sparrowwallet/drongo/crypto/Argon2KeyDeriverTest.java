package com.sparrowwallet.drongo.crypto;

import com.sparrowwallet.drongo.Utils;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;

public class Argon2KeyDeriverTest {
    @Test
    public void noPasswordTest() {
        String password = "";

        Argon2KeyDeriver.Argon2Parameters testParams = Argon2KeyDeriver.TEST_PARAMETERS;
        byte[] salt = new byte[testParams.saltLength];
        Argon2KeyDeriver keyDeriver = new Argon2KeyDeriver(testParams, salt);
        Key key = keyDeriver.deriveKey(password);

        String hex = Utils.bytesToHex(key.getKeyBytes());
        Assertions.assertEquals("6f6600a054c0271b96788906f62dfb1323c37b761715a0ae95ac524e4e1f2811", hex);
    }

    @Test
    public void testArgon2() {
        String password = "thisisapassword";

        Argon2KeyDeriver keyDeriver = new Argon2KeyDeriver(Argon2KeyDeriver.TEST_PARAMETERS);
        Key key = keyDeriver.deriveKey(password);

        KeyCrypter keyCrypter = new AESKeyCrypter();

        String message = "absent essay fox snake vast pumpkin height crouch silent bulb excuse razor";
        byte[] messageBytes = message.getBytes(StandardCharsets.UTF_8);

        byte[] iv = new byte[16];
        SecureRandom secureRandom = new SecureRandom();
        secureRandom.nextBytes(iv);

        EncryptedData encrypted = keyCrypter.encrypt(messageBytes, iv, key);

        //Decrypt

        Argon2KeyDeriver keyDeriver2 = new Argon2KeyDeriver(Argon2KeyDeriver.TEST_PARAMETERS, encrypted.getKeySalt());
        Key key2 = keyDeriver2.deriveKey(password);

        byte[] decrypted = keyCrypter.decrypt(encrypted, key2);
        String decryptedMessage = new String(decrypted, StandardCharsets.UTF_8);

        Assertions.assertEquals(message, decryptedMessage);
    }

    @Test
    public void defaultConstructorsUseTheWalletParametersEvenUnderGradle() {
        //The property the old downgrade keyed on is set in this very JVM: nothing may pick the weak parameters from it any more
        Assertions.assertNotNull(System.getProperty("org.gradle.test.worker"));
        Assertions.assertSame(Argon2KeyDeriver.SPRW1_PARAMETERS, new Argon2KeyDeriver().getParameters());
        Assertions.assertSame(Argon2KeyDeriver.SPRW1_PARAMETERS, new Argon2KeyDeriver(new byte[16]).getParameters());
        Assertions.assertSame(Argon2KeyDeriver.SPRW1_PARAMETERS, ((Argon2KeyDeriver)EncryptionType.Deriver.ARGON2.getKeyDeriver()).getParameters());
        Assertions.assertSame(Argon2KeyDeriver.SPRW1_PARAMETERS, ((Argon2KeyDeriver)EncryptionType.Deriver.ARGON2.getKeyDeriver(new byte[16])).getParameters());
    }

    @Test
    public void walletParametersStillDeriveTheKeyExistingWalletsUse() {
        //Computed with the unpatched Argon2KeyDeriver (base b3f421a, run outside Gradle so the production parameters applied).
        //Wallet files do not store the parameters: if this changes, every existing wallet stops opening.
        Argon2KeyDeriver keyDeriver = new Argon2KeyDeriver(new byte[16]);
        Key key = keyDeriver.deriveKey("kat-password");
        Assertions.assertEquals("eef8c6775b61d38c3dc283f5cace254c68c84acbb5a52474ecf39af0b6e586c7", Utils.bytesToHex(key.getKeyBytes()));
    }

    @Test
    public void deriveECKeyIsTheDerivedKey() {
        byte[] salt = new byte[Argon2KeyDeriver.TEST_PARAMETERS.saltLength];
        Argon2KeyDeriver keyDeriver = new Argon2KeyDeriver(Argon2KeyDeriver.TEST_PARAMETERS, salt);
        ECKey ecKey = keyDeriver.deriveECKey("thisisapassword");
        Key key = keyDeriver.deriveKey("thisisapassword");
        Assertions.assertArrayEquals(key.getKeyBytes(), ecKey.getPrivKeyBytes());
    }

//    @Test
//    public void findIterations() {
//        Argon2 argon2 = Argon2Factory.create();
//        // 1000 = The hash call must take at most 1000 ms
//        // 65536 = Memory cost
//        // 1 = parallelism
//        int iterations = Argon2Helper.findIterations(argon2, 500, 256*1024, 4);
//
//        System.out.println("Optimal number of iterations: " + iterations);
//    }
}
