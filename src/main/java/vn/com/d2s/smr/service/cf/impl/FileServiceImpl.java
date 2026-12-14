package vn.com.d2s.smr.service.cf.impl;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import vn.com.d2s.smr.common.TransactionCallbacks;
import vn.com.d2s.smr.dto.cf.file.FileDownloadResponse;
import vn.com.d2s.smr.dto.cf.file.MeetingFileItemResponse;
import vn.com.d2s.smr.dto.cf.file.UploadedFileResponse;
import vn.com.d2s.smr.entity.cf.CmFile;
import vn.com.d2s.smr.entity.mt.MeetingInfo;
import vn.com.d2s.smr.repository.cf.CmFileRepository;
import vn.com.d2s.smr.repository.mt.MeetingInfoRepository;
import vn.com.d2s.smr.repository.mt.MeetingPersonalRepository;
import vn.com.d2s.smr.service.cf.FileService;
import vn.com.d2s.smr.service.cf.ObjectStorageService;
import vn.com.d2s.smr.service.mt.MeetingEventPublisher;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

@Service
public class FileServiceImpl implements FileService {

    private static final Set<String> RECORDING_EXTENSIONS = Set.of(".mp4", ".webm", ".mkv", ".mp3", ".wav", ".ogg");
    private static final long MAX_RECORDING_SIZE = 2L * 1024 * 1024 * 1024; // 2GB

    /** P7: giới hạn tài liệu cuộc họp lấy từ Cấu hình hệ thống (null trong unit test → mặc định). */
    private vn.com.d2s.smr.service.sy.SettingService settingService;
    private PlatformTransactionManager transactionManager;

    @Autowired(required = false)
    void setSettingService(vn.com.d2s.smr.service.sy.SettingService settingService) {
        this.settingService = settingService;
    }

    @Autowired(required = false)
    void setTransactionManager(PlatformTransactionManager transactionManager) {
        this.transactionManager = transactionManager;
    }

    private <T> T inTransaction(boolean readOnly, Supplier<T> action) {
        if (transactionManager == null) {
            return action.get();
        }
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setReadOnly(readOnly);
        return template.execute(status -> action.get());
    }

    private final CmFileRepository cmFileRepository;
    private final MeetingInfoRepository meetingInfoRepository;
    private final MeetingPersonalRepository meetingPersonalRepository;
    private final ObjectStorageService storageService;
    private final MeetingEventPublisher eventPublisher;
    private final Clock clock;
    private vn.com.d2s.smr.config.AdminAccess adminAccess;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setAdminAccess(vn.com.d2s.smr.config.AdminAccess adminAccess) {
        this.adminAccess = adminAccess;
    }

    /** Thành viên cuộc họp hoặc Admin hệ thống. */
    private boolean canAccessMeeting(String meetingId, String user) {
        return meetingPersonalRepository.existsByMeetingIdAndUserName(meetingId, user)
                || (adminAccess != null && adminAccess.isAdmin(user));
    }

    public FileServiceImpl(
            CmFileRepository cmFileRepository,
            MeetingInfoRepository meetingInfoRepository,
            MeetingPersonalRepository meetingPersonalRepository,
            ObjectStorageService storageService,
            MeetingEventPublisher eventPublisher,
            Clock clock
    ) {
        this.cmFileRepository = cmFileRepository;
        this.meetingInfoRepository = meetingInfoRepository;
        this.meetingPersonalRepository = meetingPersonalRepository;
        this.storageService = storageService;
        this.eventPublisher = eventPublisher;
        this.clock = clock;
    }

    @Override
    public List<UploadedFileResponse> uploadFilesRecord(String meetingId, List<MultipartFile> files) {
        String referenceFileId = inTransaction(true, () -> meetingInfoRepository.findByIdAndDeletedFalse(meetingId)
                .map(MeetingInfo::getReferenceFileId)
                .orElseThrow(() -> new NoSuchElementException("Không tìm thấy cuộc họp.")));

        if (files == null || files.isEmpty()) {
            throw new IllegalArgumentException("Không có file recording.");
        }

        List<UploadedFileResponse> result = new ArrayList<>();
        LocalDateTime now = LocalDateTime.now(clock);

        for (MultipartFile file : files) {
            String originalFileName = file.getOriginalFilename();
            String ext = getExtension(originalFileName);

            if (file.getSize() <= 0 || file.getSize() > MAX_RECORDING_SIZE || !RECORDING_EXTENSIONS.contains(ext.toLowerCase())) {
                throw new IllegalArgumentException("File " + originalFileName + " không hợp lệ.");
            }

            String id = UUID.randomUUID().toString().replace("-", "");
            String objectName = "meetings/" + meetingId + "/recordings/" + id + ext.toLowerCase();
            String mime = file.getContentType() != null ? file.getContentType() : "application/octet-stream";

            try (InputStream is = file.getInputStream()) {
                storageService.upload(objectName, is, file.getSize(), mime);
            } catch (IOException e) {
                throw new RuntimeException("Lỗi đọc file upload: " + e.getMessage(), e);
            }

            CmFile entity = new CmFile();
            entity.setId(id);
            entity.setFileName(getCleanFileName(originalFileName));
            entity.setFileSize(BigDecimal.valueOf(file.getSize()));
            entity.setMimeType(mime);
            entity.setExtension(ext);
            entity.setType(2);
            entity.setIcon("recording");
            entity.setReferenceFileId(referenceFileId);
            entity.setMinutesFile(false);
            entity.setOrderNumber(0);
            entity.setVoiceToText("");
            entity.setBucketName(storageService.getBucketName());
            entity.setObjectName(objectName);
            entity.setCreateBy("jibri");
            entity.setCreateDate(now);
            entity.setUpdateBy("jibri");
            entity.setUpdateDate(now);

            try {
                inTransaction(false, () -> cmFileRepository.save(entity));
            } catch (Exception ex) {
                storageService.delete(objectName);
                throw ex;
            }

            result.add(new UploadedFileResponse(entity.getId(), entity.getFileName(), entity.getFileSize(), entity.getMimeType()));
        }

        return result;
    }

    /** Giới hạn mỗi phần ghi hình (khớp client_max_body_size 210m của nginx). FE tự cắt phần ~10 phút. */
    private static final long MAX_RECORDING_PART_SIZE = 200L * 1024 * 1024;

    @Override
    public UploadedFileResponse uploadMeetingRecording(String user, String meetingId, MultipartFile file) {
        String referenceFileId = inTransaction(true, () -> meetingInfoRepository.findByIdAndDeletedFalse(meetingId)
                .map(MeetingInfo::getReferenceFileId)
                .orElseThrow(() -> new NoSuchElementException("Không tìm thấy cuộc họp.")));
        if (file == null || file.isEmpty() || file.getSize() <= 0) {
            throw new IllegalArgumentException("Không có dữ liệu ghi hình.");
        }
        String originalFileName = file.getOriginalFilename();
        String ext = getExtension(originalFileName).toLowerCase();
        if (!RECORDING_EXTENSIONS.contains(ext) || file.getSize() > MAX_RECORDING_PART_SIZE) {
            throw new IllegalArgumentException("File ghi hình không hợp lệ (định dạng hoặc quá " + (MAX_RECORDING_PART_SIZE >> 20) + "MB).");
        }
        String id = UUID.randomUUID().toString().replace("-", "");
        String objectName = "meetings/" + meetingId + "/recordings/" + id + ext;
        String mime = file.getContentType() != null ? file.getContentType() : "application/octet-stream";
        try (InputStream is = file.getInputStream()) {
            storageService.upload(objectName, is, file.getSize(), mime);
        } catch (IOException e) {
            throw new RuntimeException("Lỗi đọc file upload: " + e.getMessage(), e);
        }
        LocalDateTime now = LocalDateTime.now(clock);
        CmFile entity = new CmFile();
        entity.setId(id);
        entity.setFileName(getCleanFileName(originalFileName));
        entity.setFileSize(BigDecimal.valueOf(file.getSize()));
        entity.setMimeType(mime);
        entity.setExtension(ext);
        entity.setType(2);
        entity.setIcon("recording");
        entity.setReferenceFileId(referenceFileId);
        entity.setMinutesFile(false);
        entity.setOrderNumber(0);
        entity.setVoiceToText("");
        entity.setBucketName(storageService.getBucketName());
        entity.setObjectName(objectName);
        entity.setCreateBy(user);
        entity.setCreateDate(now);
        entity.setUpdateBy(user);
        entity.setUpdateDate(now);
        try {
            inTransaction(false, () -> cmFileRepository.save(entity));
        } catch (Exception ex) {
            storageService.delete(objectName);
            throw ex;
        }
        return new UploadedFileResponse(entity.getId(), entity.getFileName(), entity.getFileSize(), entity.getMimeType());
    }

    @Override
    public MeetingFileItemResponse uploadMeetingFile(String user, String meetingId, MultipartFile file) {
        String referenceFileId = inTransaction(true, () -> {
            MeetingInfo meeting = meetingInfoRepository.findByIdAndDeletedFalse(meetingId)
                    .orElseThrow(() -> new NoSuchElementException("Không tìm thấy cuộc họp."));
            if (!canAccessMeeting(meetingId, user)) {
                throw new SecurityException("Bạn không phải thành viên cuộc họp này.");
            }
            return meeting.getReferenceFileId();
        });

        if (file == null || file.isEmpty() || file.getSize() <= 0) {
            throw new IllegalArgumentException("Chưa chọn file.");
        }

        String originalFileName = file.getOriginalFilename();
        String ext = getExtension(originalFileName);
        vn.com.d2s.smr.common.UploadLimits.from(settingService).check(originalFileName, file.getSize());

        String id = UUID.randomUUID().toString().replace("-", "");
        String objectName = "meetings/" + meetingId + "/docs/" + id + ext.toLowerCase();
        String mime = file.getContentType() != null ? file.getContentType() : "application/octet-stream";

        try (InputStream is = file.getInputStream()) {
            storageService.upload(objectName, is, file.getSize(), mime);
        } catch (IOException e) {
            throw new RuntimeException("Lỗi đọc file upload: " + e.getMessage(), e);
        }

        LocalDateTime now = LocalDateTime.now(clock);
        CmFile entity = new CmFile();
        entity.setId(id);
        entity.setFileName(getCleanFileName(originalFileName));
        entity.setFileSize(BigDecimal.valueOf(file.getSize()));
        entity.setMimeType(mime);
        entity.setExtension(ext);
        entity.setType(1);
        entity.setIcon("doc");
        entity.setReferenceFileId(referenceFileId);
        entity.setMinutesFile(false);
        entity.setOrderNumber(0);
        entity.setVoiceToText("");
        entity.setBucketName(storageService.getBucketName());
        entity.setObjectName(objectName);
        entity.setCreateBy(user);
        entity.setCreateDate(now);
        entity.setUpdateBy(user);
        entity.setUpdateDate(now);

        try {
            inTransaction(false, () -> cmFileRepository.save(entity));
        } catch (Exception ex) {
            storageService.delete(objectName);
            throw ex;
        }

        TransactionCallbacks.afterCommit(() ->
                eventPublisher.publishFilesChanged(meetingId, entity.getId(), "added"));

        return new MeetingFileItemResponse(
                entity.getId(),
                entity.getFileName(),
                entity.getFileSize(),
                entity.getMimeType(),
                entity.getType(),
                entity.getCreateDate()
        );
    }

    @Override
    @Transactional(readOnly = true)
    public List<MeetingFileItemResponse> getMeetingFiles(String user, String meetingId) {
        if (!canAccessMeeting(meetingId, user)) {
            throw new SecurityException("Bạn không phải thành viên cuộc họp này.");
        }

        String referenceFileId = meetingInfoRepository.findById(meetingId)
                .map(MeetingInfo::getReferenceFileId)
                .orElse("");

        return cmFileRepository.findByReferenceFileIdOrderByCreateDateDesc(referenceFileId)
                .stream()
                .map(f -> new MeetingFileItemResponse(
                        f.getId(),
                        f.getFileName(),
                        f.getFileSize(),
                        f.getMimeType(),
                        f.getType(),
                        f.getCreateDate()
                ))
                .toList();
    }

    @Override
    public FileDownloadResponse getDownloadUrl(String user, String fileId) {
        String objectName = inTransaction(true, () -> {
            CmFile file = cmFileRepository.findById(fileId)
                    .orElseThrow(() -> new NoSuchElementException("Không tìm thấy tệp tin."));

            String meetingId = meetingInfoRepository.findFirstByReferenceFileId(file.getReferenceFileId())
                    .map(MeetingInfo::getId)
                    .orElse(null);

            if (meetingId == null || !canAccessMeeting(meetingId, user)) {
                throw new SecurityException("Bạn không phải thành viên cuộc họp này.");
            }
            return file.getObjectName();
        });

        String url = storageService.getDownloadUrl(objectName, 900);
        return new FileDownloadResponse(url, 900);
    }

    private String getExtension(String fileName) {
        if (fileName == null || !fileName.contains(".")) {
            return "";
        }
        return fileName.substring(fileName.lastIndexOf("."));
    }

    private String getCleanFileName(String fileName) {
        if (fileName == null) {
            return "";
        }
        int lastSlash = Math.max(fileName.lastIndexOf('/'), fileName.lastIndexOf('\\'));
        if (lastSlash >= 0) {
            return fileName.substring(lastSlash + 1);
        }
        return fileName;
    }
}
