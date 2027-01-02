package com.tencent.qqnt.patcher;

import com.android.apksig.ApkSignerEngine;
import com.android.apksig.DefaultApkSignerEngine;
import com.android.apksig.SigningCertificateLineage;
import com.android.apksig.apk.ApkSigningBlockNotFoundException;
import com.android.apksig.apk.ApkUtils;
import com.android.apksig.internal.zip.ZipUtils;
import com.android.apksig.util.DataSource;
import com.android.apksig.util.DataSources;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

/**
 * In-place APK Signing Block injector backed by official com.android.apksig.
 * Preserves [0 .. entriesEnd) byte-for-byte (NeoPacker multiplexed entries,
 * 4KB/16KB alignment, and existing META-INF/* entries such as ANDROIDR.SF).
 */
public class RotationSigner {

    private static String env(String key) {
        String v = System.getenv(key);
        return v == null ? "" : v.trim();
    }

    private static int envInt(String key, int defVal) {
        String v = env(key);
        if (v.isEmpty()) return defVal;
        return Integer.parseInt(v);
    }

    private static byte[] readAllBytes(File file) throws IOException {
        try (InputStream is = new FileInputStream(file);
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) != -1) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        }
    }

    private static KeyStore loadKeyStore(File ksFile, char[] storePass) throws Exception {
        Exception lastErr = null;
        String[] types = new String[]{"PKCS12", "JKS"};
        for (String type : types) {
            try {
                KeyStore ks = KeyStore.getInstance(type);
                try (InputStream is = new FileInputStream(ksFile)) {
                    ks.load(is, storePass);
                }
                return ks;
            } catch (Exception e) {
                lastErr = e;
            }
        }
        throw new IOException("无法加载密钥库 " + ksFile.getAbsolutePath(), lastErr);
    }

    private static PrivateKey loadPk8PrivateKey(File pk8File) throws Exception {
        byte[] keyBytes = readAllBytes(pk8File);
        PKCS8EncodedKeySpec spec = new PKCS8EncodedKeySpec(keyBytes);
        String[] algs = new String[]{"RSA", "EC", "DSA"};
        Exception lastErr = null;
        for (String alg : algs) {
            try {
                return KeyFactory.getInstance(alg).generatePrivate(spec);
            } catch (Exception e) {
                lastErr = e;
            }
        }
        throw new IllegalArgumentException(
                "无法解析 PKCS#8 DER 私钥（若已加密，请先转为 PKCS12 密钥库）: " + pk8File.getAbsolutePath(),
                lastErr
        );
    }

    private static List<X509Certificate> loadCertificates(File certFile) throws Exception {
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        List<X509Certificate> list = new ArrayList<>();
        try (InputStream is = new FileInputStream(certFile)) {
            for (Certificate c : cf.generateCertificates(is)) {
                if (c instanceof X509Certificate) {
                    list.add((X509Certificate) c);
                }
            }
        }
        if (list.isEmpty()) {
            throw new IllegalArgumentException("证书文件为空: " + certFile.getAbsolutePath());
        }
        return list;
    }

    private static DefaultApkSignerEngine.SignerConfig loadSignerFromEnv(
            String signerName,
            String ksEnv,
            String aliasEnv,
            String ksPassEnv,
            String keyPassEnv,
            String pk8Env,
            String certEnv
    ) throws Exception {
        String ksPath = env(ksEnv);
        String pk8Path = env(pk8Env);
        String certPath = env(certEnv);

        if (!ksPath.isEmpty()) {
            File ksFile = new File(ksPath);
            if (!ksFile.isFile()) {
                throw new IllegalArgumentException(ksEnv + " 指向的文件不存在: " + ksPath);
            }
            char[] storePass = env(ksPassEnv).toCharArray();
            String keyPassStr = env(keyPassEnv);
            char[] keyPass = keyPassStr.isEmpty() ? storePass : keyPassStr.toCharArray();

            KeyStore ks = loadKeyStore(ksFile, storePass);
            String alias = env(aliasEnv);
            if (alias.isEmpty()) {
                List<String> keyAliases = new ArrayList<>();
                Enumeration<String> en = ks.aliases();
                while (en.hasMoreElements()) {
                    String a = en.nextElement();
                    if (ks.isKeyEntry(a)) keyAliases.add(a);
                }
                if (keyAliases.size() != 1) {
                    throw new IllegalArgumentException(
                            aliasEnv + " 未指定，且密钥库包含 " + keyAliases.size() + " 个密钥条目"
                    );
                }
                alias = keyAliases.get(0);
            }

            java.security.Key key = ks.getKey(alias, keyPass);
            if (!(key instanceof PrivateKey)) {
                throw new IllegalArgumentException("条目不是私钥: " + alias);
            }
            Certificate[] chain = ks.getCertificateChain(alias);
            if (chain == null || chain.length == 0) {
                Certificate single = ks.getCertificate(alias);
                if (!(single instanceof X509Certificate)) {
                    throw new IllegalArgumentException("条目缺少 X.509 证书: " + alias);
                }
                return new DefaultApkSignerEngine.SignerConfig.Builder(
                        signerName,
                        (PrivateKey) key,
                        Collections.singletonList((X509Certificate) single)
                ).build();
            }
            List<X509Certificate> certs = new ArrayList<>();
            for (Certificate c : chain) {
                if (c instanceof X509Certificate) {
                    certs.add((X509Certificate) c);
                }
            }
            if (certs.isEmpty()) {
                throw new IllegalArgumentException("证书链不包含 X.509 证书: " + alias);
            }
            return new DefaultApkSignerEngine.SignerConfig.Builder(
                    signerName, (PrivateKey) key, certs
            ).build();
        }

        if (!pk8Path.isEmpty() || !certPath.isEmpty()) {
            if (pk8Path.isEmpty() || certPath.isEmpty()) {
                throw new IllegalArgumentException(pk8Env + " 与 " + certEnv + " 必须成对配置");
            }
            File pk8File = new File(pk8Path);
            File certFile = new File(certPath);
            if (!pk8File.isFile()) {
                throw new IllegalArgumentException(pk8Env + " 指向的文件不存在: " + pk8Path);
            }
            if (!certFile.isFile()) {
                throw new IllegalArgumentException(certEnv + " 指向的文件不存在: " + certPath);
            }
            return new DefaultApkSignerEngine.SignerConfig.Builder(
                    signerName,
                    loadPk8PrivateKey(pk8File),
                    loadCertificates(certFile)
            ).build();
        }

        return null;
    }

    private static void copyRegion(FileChannel src, long srcOffset, long size, FileChannel dst) throws IOException {
        long remaining = size;
        long pos = srcOffset;
        while (remaining > 0) {
            long transferred = src.transferTo(pos, remaining, dst);
            if (transferred <= 0) {
                throw new IOException("FileChannel.transferTo 中断，剩余字节: " + remaining);
            }
            pos += transferred;
            remaining -= transferred;
        }
    }

    private static void writeFully(FileChannel ch, ByteBuffer buf) throws IOException {
        while (buf.hasRemaining()) {
            ch.write(buf);
        }
    }

    public static void main(String[] args) {
        if (args.length < 2) {
            System.err.println("用法: java RotationSigner <input_apk> <output_apk>");
            System.exit(1);
        }

        File inFile = new File(args[0]);
        File outFile = new File(args[1]);
        if (!inFile.isFile()) {
            System.err.println("[RotationSigner] 输入 APK 不存在: " + inFile.getAbsolutePath());
            System.exit(1);
        }

        File tmpOut = new File(outFile.getAbsolutePath() + ".signing.tmp");
        boolean moved = false;

        try {
            int minSdk = envInt("PATCH_MIN_SDK", 24);
            int rotationMinSdk = envInt("PATCH_ROTATION_MIN_SDK", 28);
            if (rotationMinSdk < 28) {
                throw new IllegalArgumentException("PATCH_ROTATION_MIN_SDK 必须 >= 28，当前为: " + rotationMinSdk);
            }

            DefaultApkSignerEngine.SignerConfig newSigner = loadSignerFromEnv(
                    "CERT2",
                    "PATCH_SIGN_KS", "PATCH_SIGN_ALIAS", "PATCH_SIGN_KS_PASS", "PATCH_SIGN_KEY_PASS",
                    "PATCH_SIGN_PK8", "PATCH_SIGN_CERT"
            );
            if (newSigner == null) {
                throw new IllegalArgumentException("未配置正式签名私钥（PATCH_SIGN_KS 或 PATCH_SIGN_PK8/PATCH_SIGN_CERT）");
            }

            DefaultApkSignerEngine.SignerConfig oldSigner = loadSignerFromEnv(
                    "CERT",
                    "PATCH_OLD_KS", "PATCH_OLD_ALIAS", "PATCH_OLD_KS_PASS", "PATCH_OLD_KEY_PASS",
                    "PATCH_OLD_PK8", "PATCH_OLD_CERT"
            );

            String lineagePath = env("PATCH_SIGN_LINEAGE");
            SigningCertificateLineage lineage = null;
            if (!lineagePath.isEmpty()) {
                File lineageFile = new File(lineagePath);
                if (!lineageFile.isFile()) {
                    throw new IllegalArgumentException("PATCH_SIGN_LINEAGE 指向的文件不存在: " + lineagePath);
                }
                lineage = SigningCertificateLineage.readFromFile(lineageFile);
            }

            if (oldSigner != null && lineage == null) {
                throw new IllegalArgumentException("配置了旧签名者（PATCH_OLD_*）时必须同时提供 PATCH_SIGN_LINEAGE");
            }
            if (lineage != null && oldSigner == null && minSdk < rotationMinSdk) {
                throw new IllegalArgumentException(
                        "仅配置新签名者且 minSdk=" + minSdk + " < rotationMinSdk=" + rotationMinSdk +
                        " 时，Android 7-8.1 无法通过 V2 兼容旧签名；请同时配置旧签名者（PATCH_OLD_*）或将 PATCH_MIN_SDK 提高到 " + rotationMinSdk
                );
            }

            List<DefaultApkSignerEngine.SignerConfig> signers = new ArrayList<>();
            if (oldSigner != null) {
                signers.add(oldSigner);
            }
            signers.add(newSigner);

            DefaultApkSignerEngine.Builder engineBuilder = new DefaultApkSignerEngine.Builder(signers, minSdk)
                    .setV1SigningEnabled(false)
                    .setV2SigningEnabled(true)
                    .setV3SigningEnabled(true)
                    .setDebuggableApkPermitted(true)
                    .setOtherSignersSignaturesPreserved(false);
            if (lineage != null) {
                engineBuilder.setSigningCertificateLineage(lineage);
                engineBuilder.setMinSdkVersionForRotation(rotationMinSdk);
            }

            try (RandomAccessFile inRaf = new RandomAccessFile(inFile, "r");
                 RandomAccessFile outRaf = new RandomAccessFile(tmpOut, "rw");
                 ApkSignerEngine engine = engineBuilder.build()) {

                outRaf.setLength(0L);
                FileChannel inCh = inRaf.getChannel();
                FileChannel outCh = outRaf.getChannel();
                DataSource inputDs = DataSources.asDataSource(inRaf);

                ApkUtils.ZipSections zipSections = ApkUtils.findZipSections(inputDs);
                long origCdOffset = zipSections.getZipCentralDirectoryOffset();
                long cdSize = zipSections.getZipCentralDirectorySizeBytes();
                if (cdSize > Integer.MAX_VALUE) {
                    throw new IOException("ZIP Central Directory 过大: " + cdSize);
                }

                long entriesEndOffset = origCdOffset;
                try {
                    ApkUtils.ApkSigningBlock existing = ApkUtils.findApkSigningBlock(inputDs, zipSections);
                    entriesEndOffset = existing.getStartOffset();
                } catch (ApkSigningBlockNotFoundException ignored) {
                }

                DataSource entriesDs = inputDs.slice(0L, entriesEndOffset);
                DataSource cdDs = inputDs.slice(origCdOffset, cdSize);

                ByteBuffer rawEocd = zipSections.getZipEndOfCentralDirectory();
                rawEocd.rewind();
                ByteBuffer eocdCopy = ByteBuffer.allocate(rawEocd.remaining());
                eocdCopy.put(rawEocd);
                eocdCopy.flip();
                eocdCopy.order(ByteOrder.LITTLE_ENDIAN);
                ZipUtils.setZipEocdCentralDirectoryOffset(eocdCopy, entriesEndOffset);
                eocdCopy.position(0);

                engine.inputApkSigningBlock(null);
                ApkSignerEngine.OutputApkSigningBlockRequest2 req =
                        engine.outputZipSections2(entriesDs, cdDs, DataSources.asDataSource(eocdCopy));
                if (req == null) {
                    throw new IllegalStateException("apksig 未生成 APK Signing Block");
                }

                int padding = req.getPaddingSizeBeforeApkSigningBlock();
                byte[] signingBlock = req.getApkSigningBlock();
                long newCdOffset = entriesEndOffset + padding + signingBlock.length;

                copyRegion(inCh, 0L, entriesEndOffset, outCh);
                if (padding > 0) {
                    writeFully(outCh, ByteBuffer.allocate(padding));
                }
                writeFully(outCh, ByteBuffer.wrap(signingBlock));
                copyRegion(inCh, origCdOffset, cdSize, outCh);

                ZipUtils.setZipEocdCentralDirectoryOffset(eocdCopy, newCdOffset);
                eocdCopy.position(0);
                writeFully(outCh, eocdCopy);

                req.done();
                engine.outputDone();
            }

            try {
                Files.move(tmpOut.toPath(), outFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmpOut.toPath(), outFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;

            String mode = (lineage != null)
                    ? ("V2+V3 轮换 (minSdk=" + minSdk + ", rotationMinSdk=" + rotationMinSdk + ", signers=" + signers.size() + ")")
                    : ("V2+V3 单私钥 (minSdk=" + minSdk + ")");
            System.out.println("[RotationSigner] 原地签名块注入完成: " + mode + ", size=" + outFile.length() + " bytes");

        } catch (Throwable t) {
            System.err.println("[RotationSigner] 失败: " + t.getMessage());
            t.printStackTrace();
            System.exit(1);
        } finally {
            if (!moved && tmpOut.exists()) {
                tmpOut.delete();
            }
        }
    }
}