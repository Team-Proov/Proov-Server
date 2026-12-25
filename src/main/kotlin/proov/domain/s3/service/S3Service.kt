package proov.domain.s3.service

import org.springframework.data.domain.Limit
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import proov.domain.s3.component.ImageStorage
import proov.domain.s3.dto.command.IssueImageUploadUrlCommand
import proov.domain.s3.dto.response.ImageResponse
import proov.domain.s3.entity.Image
import proov.domain.s3.enums.ImageContentType
import proov.domain.s3.enums.ImageStatus
import proov.domain.s3.enums.ImageTargetType
import proov.domain.s3.policy.ImageUploadPolicy
import proov.domain.s3.repository.ImageRepository
import proov.global.config.S3Properties
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Clock
import java.time.Instant

// 사진 기록의 업로드 예약과 완료 확정, 다른 도메인의 사진 연결과 조회, 정리 작업의 DB 구간을 맡는다.
// 서버가 받아 저장하는 방식과 앱이 직접 올리는 방식이 같은 기록과 객체 키 규칙을 쓴다.
// 연결과 분리는 DB만 확인하며 S3를 호출하지 않는다. 업로드 전송과 주소 서명은 예약이 커밋된 뒤 파사드가,
// 정리 작업의 S3 삭제는 두 트랜잭션 사이에서 스케줄러가 호출한다.
@Service
class S3Service(
    private val imageRepository: ImageRepository,
    private val imageStorage: ImageStorage,
    private val properties: S3Properties,
    private val clock: Clock,
) {
    // S3로 보내기 전에 대기 상태의 기록을 먼저 커밋한다. 전송이나 응답이 중간에 끊겨도 정리 작업이 객체를 찾아 지울 수 있다.
    // 버킷을 설정하지 않은 환경에서는 요청마다 쓰지 못할 기록이 쌓이지 않도록 저장하기 전에 거절한다.
    @Transactional
    fun reserveImage(
        userId: String,
        contentType: ImageContentType,
        sizeBytes: Long,
        requestedAt: Instant,
    ): Image {
        imageStorage.checkAvailable()

        return imageRepository.save(
            Image.create(userId, contentType, sizeBytes, requestedAt),
        )
    }

    // 앱이 직접 올릴 사진의 형식과 크기를 확인하고 대기 상태의 기록을 저장한다. 업로드 주소 발급 API의 파사드가 쓴다.
    // 업로드 주소 서명은 이 트랜잭션이 커밋된 뒤 파사드가 트랜잭션 밖에서 한다.
    @Transactional
    fun reserveImageForUploadUrl(
        userId: String,
        command: IssueImageUploadUrlCommand,
        requestedAt: Instant,
    ): Image {
        // 사진이 아닌 파일과 10MB를 넘는 파일은 앱이 안내 문구를 구분하도록 서로 다른 코드로 거절한다.
        // 두 조건이 겹치면 형식 안내를 우선한다.
        val contentType = ImageContentType.fromMimeType(command.contentType)
            ?: throw CustomException(ErrorCode.IMAGE_TYPE_NOT_SUPPORTED)
        if (command.contentLength > ImageUploadPolicy.MAX_SIZE_BYTES) {
            throw CustomException(ErrorCode.IMAGE_SIZE_EXCEEDED)
        }

        // 저장하며 받은 ID가 사진 ID이자 객체 키의 일부다.
        return reserveImage(userId, contentType, command.contentLength, requestedAt)
    }

    // 잠금 없이 읽어 S3에서 확인할 대상을 얻는다. 없는 사진, 다른 회원의 사진, 정리 대상은 존재를 구분하지 않고 같은 404로 응답한다.
    fun getOwnImage(
        userId: String,
        imageId: String,
        requestedAt: Instant,
    ): Image {
        val image = imageRepository.findByIdOrNull(imageId)
        if (image == null || !image.isUsableBy(userId, requestedAt)) {
            throw CustomException(ErrorCode.IMAGE_NOT_FOUND)
        }

        return image
    }

    // S3에서 확인한 크기로 업로드 완료를 확정한다. 선언한 크기와 달라 정리 대상으로 표시했으면 false를 반환한다.
    // 그 표시를 커밋해야 하므로 오류는 이 트랜잭션이 끝난 뒤 파사드가 던진다.
    @Transactional
    fun completeImageUpload(
        userId: String,
        imageId: String,
        uploadedSizeBytes: Long,
        requestedAt: Instant,
    ): Boolean {
        // 사진 한 행을 잠근다. 같은 사진의 중복 확인 요청과 첨부, 정리 표시가 차례를 기다리고 이 트랜잭션이 끝날 때 풀린다.
        // S3를 확인하는 동안 상태가 바뀌었을 수 있어 잠근 뒤 다시 검사한다.
        val image = imageRepository.findByIdForUpdate(imageId)
        if (image == null || !image.isUsableBy(userId, requestedAt)) {
            throw CustomException(ErrorCode.IMAGE_NOT_FOUND)
        }

        // 먼저 도착한 같은 요청이 이미 확정했으면 그대로 성공이다.
        if (image.status == ImageStatus.UPLOADED) {
            return true
        }

        // 실제 S3는 서명한 Content-Length와 다른 업로드를 거절한다. 그래도 다른 크기가 저장됐다면 쓸 수 없는 사진으로 정리한다.
        if (uploadedSizeBytes != image.sizeBytes) {
            image.discard()

            return false
        }

        image.markUploaded()

        return true
    }

    // 프로필, 모임, 인증 도메인이 업로드를 마친 사진을 자기 대상에 연결한다. 대상에 대한 권한은 호출한 도메인이 먼저 확인한다.
    // MANDATORY는 호출한 도메인의 트랜잭션에 참여한다. 대상 저장이 롤백되면 사진 연결도 함께 롤백되고,
    // 트랜잭션 없이 호출하면 새로 열지 않고 즉시 실패한다.
    @Transactional(propagation = Propagation.MANDATORY)
    fun attachImage(
        uploaderUserId: String,
        imageId: String,
        targetType: ImageTargetType,
        targetId: String,
    ) {
        val attachedAt = clock.instant()

        // 사진 한 행을 잠근다. 같은 사진을 여러 대상에 동시에 연결하는 요청이 차례를 기다리고, 호출한 트랜잭션이 끝날 때 풀린다.
        // 모임과 공약 행을 잠그는 도메인에서는 그 잠금들 다음에 호출한다.
        val image = imageRepository.findByIdForUpdate(imageId)

        // 없는 사진, 다른 회원이 올린 사진, 정리 대상은 존재를 구분하지 않고 같은 404로 응답한다.
        if (image == null || !image.isUsableBy(uploaderUserId, attachedAt)) {
            throw CustomException(ErrorCode.IMAGE_NOT_FOUND)
        }

        // 업로드 주소만 발급받고 완료 확인을 거치지 않은 사진이다.
        if (image.status == ImageStatus.PENDING) {
            throw CustomException(ErrorCode.IMAGE_NOT_UPLOADED)
        }

        // 응답을 놓친 앱이 같은 대상에 다시 요청한 경우는 그대로 성공이다.
        if (image.isAttachedTo(targetType, targetId)) {
            return
        }

        // 한 사진은 한 대상에만 쓴다. 이미 다른 대상에 연결된 사진은 옮기지 않는다.
        if (image.targetId != null) {
            throw CustomException(ErrorCode.IMAGE_ALREADY_ATTACHED)
        }

        image.attachTo(targetType, targetId)
    }

    // 프로필 사진이나 모임 대표 이미지처럼 한 장만 갖는 대상에 쓴다. 새 사진을 연결한 뒤 이전 사진을 분리해 정리 대상으로 만든다.
    // 같은 대상의 동시 교체는 호출자가 대상 행(회원, 모임)을 잠가 직렬화한다.
    @Transactional(propagation = Propagation.MANDATORY)
    fun replaceImage(
        uploaderUserId: String,
        imageId: String,
        targetType: ImageTargetType,
        targetId: String,
    ) {
        attachImage(uploaderUserId, imageId, targetType, targetId)

        val targetIds = listOf(targetId)
        imageRepository.findByTargetTypeAndTargetIdInOrderById(targetType, targetIds)
            .filter { it.id != imageId }
            .forEach { it.discard() }
    }

    // 기본 이미지로 되돌리거나 대상을 삭제할 때 연결된 사진을 모두 분리해 정리 대상으로 만든다.
    @Transactional(propagation = Propagation.MANDATORY)
    fun detachAllImages(
        targetType: ImageTargetType,
        targetId: String,
    ) {
        val targetIds = listOf(targetId)
        imageRepository.findByTargetTypeAndTargetIdInOrderById(targetType, targetIds)
            .forEach { it.discard() }
    }

    // 여러 대상을 한꺼번에 삭제할 때 연결된 사진을 모두 분리해 정리 대상으로 만든다. 대상 수와 관계없이 UPDATE 한 번이다.
    @Transactional(propagation = Propagation.MANDATORY)
    fun detachImagesByTargets(
        targetType: ImageTargetType,
        targetIds: Collection<String>,
        detachedAt: Instant,
    ) {
        if (targetIds.isEmpty()) {
            return
        }

        imageRepository.discardByTargets(targetType, targetIds, detachedAt, ImageStatus.DISCARDED)
    }

    // 여러 대상의 사진을 SELECT 한 번으로 읽어 대상 ID별로 묶는다. 사진이 없는 대상은 결과에 없다.
    // 조회 주소 서명은 S3로 요청을 보내지 않으므로 대상 수가 늘어도 외부 호출이 생기지 않는다.
    fun getImagesByTargets(
        targetType: ImageTargetType,
        targetIds: Collection<String>,
    ): Map<String, List<ImageResponse>> {
        if (targetIds.isEmpty()) {
            return emptyMap()
        }

        val imagesByTargetId = LinkedHashMap<String, MutableList<ImageResponse>>()
        for (image in imageRepository.findByTargetTypeAndTargetIdInOrderById(targetType, targetIds)) {
            val targetId = image.targetId ?: continue
            val imageKey = image.objectKey()
            val viewUrl = imageStorage.presignView(imageKey)
            imagesByTargetId.getOrPut(targetId) { mutableListOf() }.add(ImageResponse.of(image.id, viewUrl))
        }

        return imagesByTargetId
    }

    // 보존 기한이 지난 미첨부 사진을 정리 대상으로 확정하고, 지울 사진 한 배치를 읽는다.
    // 정리 대상은 다시 쓸 수 없는 상태라서 이 트랜잭션이 끝난 뒤 잠금 없이 S3 객체를 지워도 연결된 사진을 건드리지 않는다.
    @Transactional
    fun discardExpiredImages(
        now: Instant,
    ): List<Image> {
        val issuedBefore = now.minus(Image.UNATTACHED_RETENTION)
        imageRepository.discardUnattachedIssuedBefore(issuedBefore, now, ImageStatus.DISCARDED)

        // 업로드 주소가 아직 유효한 사진을 지우면 앱이 같은 주소로 다시 올린 객체가 기록 없이 남아 아무도 지우지 못한다.
        // 발급 후 주소 유효 시간이 지난 사진만 고르고, 나머지는 다음 주기에 지운다.
        val uploadUrlExpiredIssuedBefore = now.minus(properties.uploadUrlTtl)
        val batchLimit = Limit.of(properties.cleanupBatchSize)

        return imageRepository.findByStatusAndIssuedAtLessThanEqualOrderById(
            ImageStatus.DISCARDED,
            uploadUrlExpiredIssuedBefore,
            batchLimit,
        )
    }

    // S3 객체를 지운 사진의 행만 지운다. 다른 서버가 같은 행을 먼저 지웠어도 결과는 같다.
    @Transactional
    fun deleteImages(
        imageIds: List<String>,
    ) {
        imageRepository.deleteAllByIdInBatch(imageIds)
    }
}
