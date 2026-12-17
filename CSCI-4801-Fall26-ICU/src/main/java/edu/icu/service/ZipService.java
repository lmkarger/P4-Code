package edu.icu.service;

import edu.icu.data.DatabaseManager;
import edu.icu.model.Student;
import edu.icu.model.Submission;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

public class ZipService {
    public record ImportResult(int importedCount, List<String> skippedRows) {}

    private final DatabaseManager db;
    private final Path extractedStorageDir;

    public ZipService(DatabaseManager db, String storageDir) {
        this.db = db;
        this.extractedStorageDir = Paths.get(storageDir);
    }

    /**
     * Imports a roster.zip containing roster.csv and photos/<studentId>.jpg (or .png).
     * CSV Format: student_id,first_name,last_name,email,section
     */
    public ImportResult importRosterZip(String zipFilePath) throws IOException {
        Path zipPath = Paths.get(zipFilePath.trim());

        if (!Files.exists(zipPath)) {
            throw new FileNotFoundException("Roster ZIP file not found: " + zipFilePath);
        }

        Files.createDirectories(extractedStorageDir);
        Path csvFile = null;

        try (ZipInputStream zis = new ZipInputStream(new FileInputStream(zipPath.toFile()))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                Path outPath = extractedStorageDir.resolve(entry.getName()).normalize();
                if (!outPath.startsWith(extractedStorageDir)) {
                    throw new IOException("Unsafe ZIP entry detected: " + entry.getName());
                }

                if (entry.isDirectory()) {
                    Files.createDirectories(outPath);
                } else {
                    Files.createDirectories(outPath.getParent());
                    Files.copy(zis, outPath, StandardCopyOption.REPLACE_EXISTING);
                    if (entry.getName().endsWith("roster.csv")) {
                        csvFile = outPath;
                    }
                }
                zis.closeEntry();
            }
        }

        if (csvFile == null || !Files.exists(csvFile)) {
            throw new IOException("Invalid roster ZIP: 'roster.csv' not found inside archive.");
        }

        int importedCount = 0;
        List<String> skippedRows = new ArrayList<>();
        List<String> lines = Files.readAllLines(csvFile, StandardCharsets.UTF_8);
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            if (line.isEmpty() || i < 1) { //ROSTER IMPORT ISSUE FIXED
                continue;
            }

            String[] parts = line.split(",", -1);
            String studentId = fieldAt(parts, 0);
            String firstName = fieldAt(parts, 1);
            String lastName = fieldAt(parts, 2);
            String email = fieldAt(parts, 3);
            String section = fieldAt(parts, 4); //STUDENT METADATA IMPORT ISSUE FIXED

            if (studentId.isEmpty() || firstName.isEmpty() || lastName.isEmpty()) {
                String missing = studentId.isEmpty() ? "missing student ID" : "missing name";
                skippedRows.add("Line " + (i + 1) + " (" + missing + "): " + line);
                continue;
            }

            String refPhotoPath = locateReferencePhoto(studentId);
            Student student = new Student(studentId, firstName, lastName, email, section, refPhotoPath);
            db.upsertStudent(student);
            importedCount++;
        }

        return new ImportResult(importedCount, skippedRows);
    }

    private static String fieldAt(String[] parts, int index) {
        return index < parts.length ? parts[index].trim() : "";
    }

    private String locateReferencePhoto(String studentId) {
        String[] extensions = {".jpg", ".jpeg", ".png", ".txt"};
        for (String ext : extensions) {
            Path candidate = extractedStorageDir.resolve("photos").resolve(studentId + ext);
            if (Files.exists(candidate)) {
                return candidate.toAbsolutePath().toString();
            }
        }
        return "";
    }

    /**
     * Exports all FLAGGED and ACCEPTED_WITH_OVERRIDE submissions + evidence files into an OCS ZIP package.
     */
    public String exportOcsPackage(String outputDir) throws IOException {
        List<Submission> flaggedList = db.getFlaggedOrOverriddenSubmissions();
        Path outFolder = Paths.get(outputDir.trim());
        Files.createDirectories(outFolder);

        String timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"));
        Path exportZipPath = outFolder.resolve("OCS_Evidence_Export_" + timestamp + ".zip");

        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(exportZipPath.toFile()))) {
            StringBuilder reportCsv = new StringBuilder();
            reportCsv.append("log_id,student_id,status,match_score,override_reason,timestamp,live_image,reference_image\n");

            int startIndex = 0; // FIXED OCS EXPORT ISSUE

            for (int i = startIndex; i < flaggedList.size(); i++) {
                Submission sub = flaggedList.get(i);
                String liveImage = addEvidenceImage(zos, sub.getLiveImagePath(), "log_" + sub.getId() + "_live");
                String referenceImage = addEvidenceImage(zos, db.getReferenceImagePath(sub.getStudentId()),
                        "log_" + sub.getId() + "_reference");

                reportCsv.append(String.format("%d,%s,%s,%.2f,%s,%s,%s,%s\n", //FIXED OCS EVIDENCE PACKAGE COMPLETENESS ISSUE
                        sub.getId(), csvField(sub.getStudentId()), sub.getStatus(),
                        sub.getMatchScore(), csvField(sub.getOverrideReason()), sub.getTimestamp(),
                        liveImage, referenceImage));
            }

            ZipEntry reportEntry = new ZipEntry("ocs_flagged_report.csv");
            zos.putNextEntry(reportEntry);
            zos.write(reportCsv.toString().getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }

        return exportZipPath.toAbsolutePath().toString();
    }

    private static String addEvidenceImage(ZipOutputStream zos, String imagePath, String baseName) throws IOException {
        if (imagePath == null || imagePath.isBlank()) {
            return "";
        }
        Path image = Paths.get(imagePath);
        if (!Files.isRegularFile(image)) {
            return "MISSING";
        }

        String fileName = image.getFileName().toString();
        int dot = fileName.lastIndexOf('.');
        String extension = dot >= 0 ? fileName.substring(dot) : "";
        String entryName = "evidence/" + baseName + extension;
        zos.putNextEntry(new ZipEntry(entryName));
        Files.copy(image, zos);
        zos.closeEntry();
        return entryName;
    }

    private static String csvField(String value) {
        if (value == null) {
            return "";
        }
        if (value.contains(",") || value.contains("\"") || value.contains("\n") || value.contains("\r")) {
            return "\"" + value.replace("\"", "\"\"") + "\"";
        }
        return value;
    }
}
