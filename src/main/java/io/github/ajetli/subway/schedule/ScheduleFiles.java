package io.github.ajetli.subway.schedule;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** One download of everything a Schedule is built from: MTA's schedule zip and its stations file. */
public record ScheduleFiles(Path zipFile, Path stationsFile) {

    /** A SHA-256 of both files' bytes. Two downloads with the same hash hold the same schedule. */
    public String contentHash() throws IOException {
        MessageDigest digest = newSha256();
        addFileBytes(digest, zipFile);
        addFileBytes(digest, stationsFile);
        return HexFormat.of().formatHex(digest.digest());
    }

    private static void addFileBytes(MessageDigest digest, Path file) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        try (InputStream input = Files.newInputStream(file)) {
            int bytesRead = input.read(buffer);
            while (bytesRead != -1) {
                digest.update(buffer, 0, bytesRead);
                bytesRead = input.read(buffer);
            }
        }
    }

    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            // Every Java runtime must ship SHA-256, so this can't happen.
            throw new IllegalStateException(e);
        }
    }
}
