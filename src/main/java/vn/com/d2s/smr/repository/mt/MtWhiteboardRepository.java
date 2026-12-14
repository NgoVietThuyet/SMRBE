package vn.com.d2s.smr.repository.mt;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import vn.com.d2s.smr.entity.mt.MtWhiteboard;

import java.time.LocalDateTime;
import java.util.Optional;

public interface MtWhiteboardRepository extends JpaRepository<MtWhiteboard, String> {

    Optional<MtWhiteboard> findFirstByMeetingId(String meetingId);

    void deleteByMeetingId(String meetingId);

    /**
     * Cập nhật nội dung bảng trắng theo kiểu optimistic lock nguyên tử ở tầng DB.
     * Trả 1 nếu đúng expectedRevision, trả 0 nếu đã có giao dịch khác tăng revision trước đó.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE MtWhiteboard b
            SET b.revision = :newRevision,
                b.contentJson = :contentJson,
                b.updatedBy = :updatedBy,
                b.updatedAt = :updatedAt
            WHERE b.id = :id AND b.revision = :expectedRevision
            """)
    int updateIfRevisionMatches(
            @Param("id") String id,
            @Param("expectedRevision") int expectedRevision,
            @Param("newRevision") int newRevision,
            @Param("contentJson") String contentJson,
            @Param("updatedBy") String updatedBy,
            @Param("updatedAt") LocalDateTime updatedAt
    );
}
