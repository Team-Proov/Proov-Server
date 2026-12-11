package proov.domain.user.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import proov.domain.s3.enums.PhotoTargetType
import proov.domain.s3.service.PhotoAttachmentService
import proov.domain.user.dto.request.UpdateProfileRequest
import proov.domain.user.dto.response.UserProfileResponse
import proov.domain.user.repository.UserRepository
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

@Service
class UserProfileService(
    private val userRepository: UserRepository,
    private val userService: UserService,
    private val photoAttachments: PhotoAttachmentService,
) {
    @Transactional(readOnly = true)
    fun getProfile(
        userId: String,
    ): UserProfileResponse {
        val member = userService.getById(userId)

        return profile(member.id, member.nickname)
    }

    // 회원 행을 먼저 잠가 동시 사진 교체를 순서대로 처리한다. 사진이나 닉네임이 유효하지 않으면 둘 다 롤백한다.
    @Transactional
    fun updateProfile(
        userId: String,
        request: UpdateProfileRequest,
    ): UserProfileResponse {
        val hasPhoto = request.photoId != null
        if ((request.nickname == null && !hasPhoto && !request.resetPhoto) || (hasPhoto && request.resetPhoto)) {
            throw CustomException(ErrorCode.INVALID_INPUT)
        }
        val member = userRepository.findByIdForUpdate(userId) ?: throw CustomException(ErrorCode.UNAUTHORIZED)
        val nickname = request.nickname?.let { userService.updateNickname(userId, it) } ?: member.nickname
        if (request.photoId != null) {
            photoAttachments.replaceSingle(userId, request.photoId, PhotoTargetType.PROFILE, userId)
        } else if (request.resetPhoto) {
            photoAttachments.detachAll(PhotoTargetType.PROFILE, userId)
        }

        return profile(userId, nickname)
    }

    private fun profile(
        userId: String,
        nickname: String,
    ): UserProfileResponse {
        val targets = listOf(userId)
        val photo = photoAttachments.readByTargets(PhotoTargetType.PROFILE, targets)[userId]?.single()

        return UserProfileResponse(userId, nickname, photo)
    }
}
