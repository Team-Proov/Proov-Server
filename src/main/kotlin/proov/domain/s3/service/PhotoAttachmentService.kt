package proov.domain.s3.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import proov.domain.s3.component.PhotoStorage
import proov.domain.s3.dto.response.PhotoResponse
import proov.domain.s3.enums.PhotoStatus
import proov.domain.s3.enums.PhotoTargetType
import proov.domain.s3.repository.StoredPhotoRepository
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Clock

// 프로필, 모임, 인증 도메인이 업로드를 마친 사진을 자기 대상에 연결하고 읽는 창구다.
// 연결과 분리는 DB만 확인하며 S3를 호출하지 않는다. 대상에 대한 권한은 호출한 도메인이 먼저 확인한다.
@Service
class PhotoAttachmentService(
    private val storedPhotoRepository: StoredPhotoRepository,
    private val photoStorage: PhotoStorage,
    private val clock: Clock,
) {
    // MANDATORY는 호출한 도메인의 트랜잭션에 참여한다. 대상 저장이 롤백되면 사진 연결도 함께 롤백되고,
    // 트랜잭션 없이 호출하면 새로 열지 않고 즉시 실패한다.
    @Transactional(propagation = Propagation.MANDATORY)
    fun attach(
        uploaderUserId: String,
        photoId: String,
        targetType: PhotoTargetType,
        targetId: String,
    ) {
        val attachedAt = clock.instant()

        // 사진 한 행을 잠근다. 같은 사진을 여러 대상에 동시에 연결하는 요청이 차례를 기다리고, 호출한 트랜잭션이 끝날 때 풀린다.
        // 모임과 공약 행을 잠그는 도메인에서는 그 잠금들 다음에 호출한다.
        val storedPhoto = storedPhotoRepository.findByIdForUpdate(photoId)

        // 없는 사진, 다른 회원이 올린 사진, 정리 대상은 존재를 구분하지 않고 같은 404로 응답한다.
        if (storedPhoto == null || !storedPhoto.isUsableBy(uploaderUserId, attachedAt)) {
            throw CustomException(ErrorCode.PHOTO_NOT_FOUND)
        }

        // 업로드 주소만 발급받고 완료 확인을 거치지 않은 사진이다.
        if (storedPhoto.status == PhotoStatus.PENDING) {
            throw CustomException(ErrorCode.PHOTO_NOT_UPLOADED)
        }

        // 응답을 놓친 앱이 같은 대상에 다시 요청한 경우는 그대로 성공이다.
        if (storedPhoto.isAttachedTo(targetType, targetId)) {
            return
        }

        // 한 사진은 한 대상에만 쓴다. 이미 다른 대상에 연결된 사진은 옮기지 않는다.
        if (storedPhoto.targetId != null) {
            throw CustomException(ErrorCode.PHOTO_ALREADY_ATTACHED)
        }

        storedPhoto.attachTo(targetType, targetId)
    }

    // 프로필 사진이나 모임 대표 이미지처럼 한 장만 갖는 대상에 쓴다. 새 사진을 연결한 뒤 이전 사진을 분리해 정리 대상으로 만든다.
    // 같은 대상의 동시 교체는 호출자가 대상 행(회원, 모임)을 잠가 직렬화한다.
    @Transactional(propagation = Propagation.MANDATORY)
    fun replaceSingle(
        uploaderUserId: String,
        photoId: String,
        targetType: PhotoTargetType,
        targetId: String,
    ) {
        attach(uploaderUserId, photoId, targetType, targetId)

        val targetIds = listOf(targetId)
        storedPhotoRepository.findByTargetTypeAndTargetIdInOrderById(targetType, targetIds)
            .filter { it.id != photoId }
            .forEach { it.discard() }
    }

    // 기본 이미지로 되돌리거나 대상을 삭제할 때 연결된 사진을 모두 분리해 정리 대상으로 만든다.
    @Transactional(propagation = Propagation.MANDATORY)
    fun detachAll(
        targetType: PhotoTargetType,
        targetId: String,
    ) {
        val targetIds = listOf(targetId)
        storedPhotoRepository.findByTargetTypeAndTargetIdInOrderById(targetType, targetIds)
            .forEach { it.discard() }
    }

    // 여러 대상의 사진을 SELECT 한 번으로 읽어 대상 ID별로 묶는다. 사진이 없는 대상은 결과에 없다.
    // 조회 주소 서명은 S3로 요청을 보내지 않으므로 대상 수가 늘어도 외부 호출이 생기지 않는다.
    fun readByTargets(
        targetType: PhotoTargetType,
        targetIds: Collection<String>,
    ): Map<String, List<PhotoResponse>> {
        if (targetIds.isEmpty()) {
            return emptyMap()
        }

        val photosByTargetId = LinkedHashMap<String, MutableList<PhotoResponse>>()
        for (storedPhoto in storedPhotoRepository.findByTargetTypeAndTargetIdInOrderById(targetType, targetIds)) {
            val targetId = storedPhoto.targetId ?: continue
            val photoKey = storedPhoto.objectKey()
            val viewUrl = photoStorage.presignView(photoKey)
            photosByTargetId.getOrPut(targetId) { mutableListOf() }.add(PhotoResponse.of(storedPhoto.id, viewUrl))
        }

        return photosByTargetId
    }
}
