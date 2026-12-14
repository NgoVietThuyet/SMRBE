package vn.com.d2s.smr.controller.cf;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import vn.com.d2s.smr.dto.cf.file.FileDownloadResponse;
import vn.com.d2s.smr.dto.cf.file.MeetingFileItemResponse;
import vn.com.d2s.smr.dto.cf.file.UploadedFileResponse;
import vn.com.d2s.smr.service.cf.FileService;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

@RestController
@RequestMapping("/api/File")
public class FileController {

    public static final String JIBRI_SECRET_HEADER = "X-Jibri-Secret";

    private final FileService fileService;
    private final String jibriUploadSecret;

    @Autowired
    public FileController(
            FileService fileService,
            @Value("${smr.jibri.upload-secret:}") String jibriUploadSecret
    ) {
        this.fileService = fileService;
        this.jibriUploadSecret = jibriUploadSecret == null ? "" : jibriUploadSecret.trim();
    }

    public FileController(FileService fileService) {
        this(fileService, "");
    }

    @PostMapping("/UploadFilesRecord")
    public ResponseEntity<?> uploadFilesRecord(
            Principal principal,
            @RequestHeader(value = JIBRI_SECRET_HEADER, required = false) String secretHeader,
            @RequestParam("meetingId") String meetingId,
            @RequestParam("files") List<MultipartFile> files
    ) {
        if (!isAuthorizedForRecordingUpload(principal, secretHeader)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("message", "Không có quyền tải lên bản ghi."));
        }
        try {
            List<UploadedFileResponse> result = fileService.uploadFilesRecord(meetingId, files);
            return ResponseEntity.ok(result);
        } catch (NoSuchElementException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("message", e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("message", e.getMessage()));
        }
    }

    private boolean isAuthorizedForRecordingUpload(Principal principal, String secretHeader) {
        if (principal != null && principal.getName() != null && !principal.getName().isBlank()) {
            return true;
        }
        if (jibriUploadSecret.isEmpty() || secretHeader == null || secretHeader.isBlank()) {
            return false;
        }
        return MessageDigest.isEqual(
                jibriUploadSecret.getBytes(StandardCharsets.UTF_8),
                secretHeader.trim().getBytes(StandardCharsets.UTF_8)
        );
    }

    @PostMapping("/Meetings/{meetingId}/files")
    public ResponseEntity<?> uploadMeetingFile(
            Principal principal,
            @PathVariable("meetingId") String meetingId,
            @RequestParam("file") MultipartFile file
    ) {
        try {
            MeetingFileItemResponse result = fileService.uploadMeetingFile(principal.getName(), meetingId, file);
            return ResponseEntity.ok(result);
        } catch (NoSuchElementException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("message", e.getMessage()));
        } catch (SecurityException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("message", e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("message", e.getMessage()));
        }
    }

    @GetMapping("/GetMeetingFiles/{meetingId}")
    public ResponseEntity<?> getMeetingFiles(
            Principal principal,
            @PathVariable("meetingId") String meetingId
    ) {
        try {
            List<MeetingFileItemResponse> result = fileService.getMeetingFiles(principal.getName(), meetingId);
            return ResponseEntity.ok(result);
        } catch (SecurityException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        } catch (NoSuchElementException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
    }

    @GetMapping("/Download/{fileId}")
    public ResponseEntity<?> download(
            Principal principal,
            @PathVariable("fileId") String fileId
    ) {
        try {
            FileDownloadResponse result = fileService.getDownloadUrl(principal.getName(), fileId);
            return ResponseEntity.ok(result);
        } catch (NoSuchElementException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        } catch (SecurityException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
    }
}
