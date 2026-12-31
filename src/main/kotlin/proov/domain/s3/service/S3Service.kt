package proov.domain.s3.service

import org.springframework.data.domain.Limit
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import proov.domain.s3.component.ImageStorage
import proov.domain.s3.dto.VerifiedSignUpImage
import proov.domain.s3.dto.command.IssueImageUploadUrlCommand
import proov.domain.s3.dto.response.ImageResponse
import proov.domain.s3.dto.response.ImageUploadUrlResponse
import proov.domain.s3.entity.Image
import proov.domain.s3.enums.ImageContentType
import proov.domain.s3.enums.ImageStatus
import proov.domain.s3.enums.ImageTargetType
import proov.domain.s3.repository.ImageRepository
import proov.global.config.S3Properties
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit

// 사진 기록의 업로드 예약과 완료 확정, 다른 도메인의 사진 연결과 조회, 정리 작업의 DB 구간을 맡는다.
// 서버가 받아 저장하는 방식과 앱이 직접 올리는 방식이 같은 기록과 객체 키 규칙을 쓴다.
// 가입 전과 가입 후 모두 예약이 커밋된 뒤 업로드 주소에 서명한다. 실제 파일 검증은 사진 행을 잠그기 전에 끝내고,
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

    // 가입 전에는 회원 행이 없다. 소셜 계정을 검증한 파사드가 넘긴 소유자 해시로 사진을 예약한다.
    // 저장소의 save 트랜잭션이 끝난 뒤에 서명한다. 주소 발급이나 가입을 중단해도 미첨부 사진 정리 대상에 남는다.
    fun issueSignUpImageUploadUrl(
        ownerHash: String,
        command: IssueImageUploadUrlCommand,
    ): ImageUploadUrlResponse {
        val requestedAt = clock.instant().truncatedTo(ChronoUnit.MICROS)
        imageStorage.checkAvailable()

        val reservation = Image.reserveForSignUp(ownerHash, command.contentType, command.contentLength, requestedAt)
        val image = imageRepository.save(reservation)
        val imageKey = image.objectKey()
        val upload = imageStorage.presignUpload(imageKey, image.contentType, image.sizeBytes, requestedAt)

        return ImageUploadUrlResponse.of(image.id, upload)
    }

    // 소유권을 먼저 확인해 다른 가입 시도의 사진으로 S3 조회를 유발하거나 업로드 여부를 알아낼 수 없게 한다.
    // 가입 트랜잭션 전에 실물을 검증한다. 직접 업로드 주소는 같은 키의 덮어쓰기를 허용하지 않는다.
    // 가입이 끝나지 않은 사진은 회원에게 귀속하지 않고 다른 미첨부 사진과 같은 기한에 정리한다.
    fun verifySignUpImage(
        imageId: String,
        ownerHash: String,
    ): VerifiedSignUpImage {
        val image = imageRepository.findByIdOrNull(imageId)
        val checkedAt = clock.instant()
        if (image == null || !image.isReservedForSignUp(ownerHash, checkedAt)) {
            throw CustomException(ErrorCode.IMAGE_NOT_FOUND)
        }

        val imageKey = image.objectKey()
        val validationError = imageStorage.validateUploadedImage(imageKey, image.sizeBytes)
        if (validationError != null) {
            throw CustomException(validationError)
        }

        return VerifiedSignUpImage.of(image.id, ownerHash)
    }

    // 가입 트랜잭션의 로그인 시도 사용과 회원 저장 다음에 사진 행을 잠근다. S3 확인 중 정리된 사진은 연결하지 않는다.
    @Transactional(propagation = Propagation.MANDATORY)
    fun attachSignUpImage(
        userId: String,
        verifiedImage: VerifiedSignUpImage,
    ) {
        val image = imageRepository.findByIdForUpdate(verifiedImage.imageId)
        val lockedAt = clock.instant()
        if (image == null || !image.isReservedForSignUp(verifiedImage.ownerHash, lockedAt)) {
            throw CustomException(ErrorCode.IMAGE_NOT_FOUND)
        }

        image.assignToNewProfile(userId)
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

    // 트랜잭션 밖에서 파일 검증을 마친 뒤 성공한 사진만 첨부할 수 있게 한다. 검증에 실패하면 정리 대상으로 남긴다.
    @Transactional
    fun completeImageUpload(
        userId: String,
        imageId: String,
        requestedAt: Instant,
        isValidImage: Boolean,
    ) {
        // 사진 한 행을 잠근다. 같은 사진의 중복 확인 요청과 첨부, 정리 표시가 차례를 기다리고 이 트랜잭션이 끝날 때 풀린다.
        // S3를 확인하는 동안 상태가 바뀌었을 수 있어 잠근 뒤 다시 검사한다.
        val image = imageRepository.findByIdForUpdate(imageId)
        if (image == null || !image.isUsableBy(userId, requestedAt)) {
            throw CustomException(ErrorCode.IMAGE_NOT_FOUND)
        }

        // 먼저 도착한 같은 요청이 이미 확정한 사진은 첨부 여부와 관계없이 그대로 둔다.
        if (image.status == ImageStatus.UPLOADED) {
            return
        }

        if (isValidImage) {
            image.markUploaded()
        } else {
            image.discard()
        }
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
    ): Image {
        // 사진 한 행을 잠근다. 같은 사진을 여러 대상에 동시에 연결하는 요청이 차례를 기다리고, 호출한 트랜잭션이 끝날 때 풀린다.
        // 모임과 공약 행을 잠그는 도메인에서는 그 잠금들 다음에 호출한다.
        val image = imageRepository.findByIdForUpdate(imageId)

        // 잠금을 기다리는 동안에도 미첨부 기한이 지날 수 있어 잠금을 얻은 시각을 기준으로 판단한다.
        // 없는 사진, 다른 회원이 올린 사진, 정리 대상은 존재를 구분하지 않고 같은 404로 응답한다.
        val attachedAt = clock.instant()
        if (image == null || !image.isUsableBy(uploaderUserId, attachedAt)) {
            throw CustomException(ErrorCode.IMAGE_NOT_FOUND)
        }

        // 업로드 주소만 발급받고 완료 확인을 거치지 않은 사진이다.
        if (image.status == ImageStatus.PENDING) {
            throw CustomException(ErrorCode.IMAGE_NOT_UPLOADED)
        }

        // 응답을 놓친 앱이 같은 대상에 다시 요청한 경우는 그대로 성공이다.
        if (image.isAttachedTo(targetType, targetId)) {
            return image
        }

        // 한 사진은 한 대상에만 쓴다. 이미 다른 대상에 연결된 사진은 옮기지 않는다.
        if (image.targetId != null) {
            throw CustomException(ErrorCode.IMAGE_ALREADY_ATTACHED)
        }

        image.attachTo(targetType, targetId)

        return image
    }

    // 프로필 사진이나 모임 대표 이미지처럼 한 장만 갖는 대상에 쓴다. 새 사진을 연결한 뒤 이전 사진을 분리해 정리 대상으로 만든다.
    // 같은 대상의 동시 교체는 호출자가 대상 행(회원, 모임)을 잠가 직렬화한다.
    @Transactional(propagation = Propagation.MANDATORY)
    fun replaceImage(
        uploaderUserId: String,
        imageId: String,
        targetType: ImageTargetType,
        targetId: String,
    ): ImageResponse {
        val image = attachImage(uploaderUserId, imageId, targetType, targetId)

        val targetIds = listOf(targetId)
        imageRepository.findByTargetTypeAndTargetIdInOrderById(targetType, targetIds)
            .filter { it.id != imageId }
            .forEach { it.discard() }

        // 연결할 때 잠근 사진으로 응답을 만든다. 교체 직후 같은 대상의 사진을 다시 조회할 필요가 없다.
        return createImageResponse(image)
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

    // 대상 하나의 사진이다. 사진이 없으면 null이고, 화면은 기본 이미지를 보여준다.
    fun getImageByTarget(
        targetType: ImageTargetType,
        targetId: String,
    ): ImageResponse? {
        return getImagesByTargets(targetType, listOf(targetId))[targetId]
    }

    // 목록 화면에서 여러 대상의 사진을 SELECT 한 번으로 읽는다. 키는 대상 ID이고 사진이 없는 대상은 결과에 없다.
    // 프로필, 모임 대표, 인증 모두 대상마다 사진이 한 장이다. 조회 주소 서명은 S3로 요청을 보내지 않는다.
    fun getImagesByTargets(
        targetType: ImageTargetType,
        targetIds: Collection<String>,
    ): Map<String, ImageResponse> {
        if (targetIds.isEmpty()) {
            return emptyMap()
        }

        val images = imageRepository.findByTargetTypeAndTargetIdInOrderById(targetType, targetIds)

        return createImageResponses(images)
    }

    // 인증 내역과 작성자 프로필처럼 한 화면에 필요한 두 종류의 사진을 최대 한 번 조회한다.
    // 한쪽에 대상이 없으면 나머지 종류만 조회하고, 사진이 없는 종류는 결과에서 생략한다.
    fun getImagesByTargetTypes(
        firstType: ImageTargetType,
        firstIds: Collection<String>,
        secondType: ImageTargetType,
        secondIds: Collection<String>,
    ): Map<ImageTargetType, Map<String, ImageResponse>> {
        val images = when {
            firstIds.isEmpty() && secondIds.isEmpty() -> return emptyMap()
            firstIds.isEmpty() -> imageRepository.findByTargetTypeAndTargetIdInOrderById(secondType, secondIds)
            secondIds.isEmpty() -> imageRepository.findByTargetTypeAndTargetIdInOrderById(firstType, firstIds)
            else -> imageRepository.findImagesByTargetTypes(firstType, firstIds, secondType, secondIds)
        }

        return images.groupBy { checkNotNull(it.targetType) }
            .mapValues { (_, imagesOfType) -> createImageResponses(imagesOfType) }
    }

    // 보존 기한이 지난 미첨부 사진을 정리 대상으로 확정하고, 지울 사진 한 배치를 읽는다.
    // 정리 대상은 다시 쓸 수 없는 상태라서 이 트랜잭션이 끝난 뒤 잠금 없이 S3 객체를 지워도 연결된 사진을 건드리지 않는다.
    @Transactional
    fun discardExpiredImages(
        now: Instant,
        afterId: String?,
    ): List<Image> {
        val issuedBefore = now.minus(Image.UNATTACHED_RETENTION)
        imageRepository.discardExpiredBatch(issuedBefore, now, properties.cleanupBatchSize)

        // 업로드 주소가 아직 유효한 사진을 지우면 앱이 같은 주소로 다시 올린 객체가 기록 없이 남아 아무도 지우지 못한다.
        // 발급 후 주소 유효 시간이 지난 사진만 고르고, 나머지는 다음 주기에 지운다.
        val uploadUrlExpiredIssuedBefore = now.minus(properties.uploadUrlTtl)
        val batchLimit = Limit.of(properties.cleanupBatchSize)

        return imageRepository.findDiscardedBatch(
            ImageStatus.DISCARDED,
            uploadUrlExpiredIssuedBefore,
            afterId,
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

    // 같은 종류의 사진만 대상 ID로 묶고 앱이 내려받을 수 있는 짧은 유효 기간의 조회 주소를 붙인다.
    private fun createImageResponses(
        images: List<Image>,
    ): Map<String, ImageResponse> {
        return images.associate { image -> checkNotNull(image.targetId) to createImageResponse(image) }
    }

    private fun createImageResponse(
        image: Image,
    ): ImageResponse {
        val viewUrl = imageStorage.presignView(image.objectKey())

        return ImageResponse.of(image.id, viewUrl)
    }
}
