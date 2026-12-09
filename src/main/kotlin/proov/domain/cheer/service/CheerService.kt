package proov.domain.cheer.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import proov.domain.cheer.dto.request.SendCheerRequest
import proov.domain.cheer.dto.response.CheerSentResponse
import proov.domain.cheer.dto.response.ReceivedCheerResponse
import proov.domain.cheer.entity.Cheer
import proov.domain.cheer.enums.CheerType
import proov.domain.cheer.repository.CheerRepository
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

@Service
class CheerService(
    private val cheerRepository: CheerRepository,
) {
    @Transactional
    fun sendCheer(
        senderId: String,
        promiseId: String,
        request: SendCheerRequest,
    ): CheerSentResponse {
        val recipientId = cheerRepository.lockCheerRecipient(promiseId, senderId)
            ?: throw CustomException(ErrorCode.RESOURCE_NOT_FOUND)
        if (recipientId == senderId) {
            throw CustomException(ErrorCode.FORBIDDEN)
        }

        val verificationId = request.verificationId
        val cheer = if (verificationId == null) {
            Cheer.create(senderId, promiseId, request.type)
        } else {
            val verification = cheerRepository.findVerificationForCheer(verificationId, promiseId)
                ?: throw CustomException(ErrorCode.RESOURCE_NOT_FOUND)
            Cheer.create(senderId, verification, request.type)
        }

        return CheerSentResponse(cheerRepository.save(cheer).id)
    }

    @Transactional(
        readOnly = true,
        isolation = Isolation.REPEATABLE_READ,
    )
    fun getReceivedCheers(
        userId: String,
        promiseId: String?,
    ): List<ReceivedCheerResponse> {
        if (promiseId != null && !cheerRepository.isOwnedPromise(userId, promiseId)) {
            throw CustomException(ErrorCode.RESOURCE_NOT_FOUND)
        }

        val counts = cheerRepository.countReceivedByType(userId, promiseId).associateBy { it.type }

        // 응원이 없는 종류도 0건으로 표시한다. 최근 수신 시각이 같으면 앱의 종류 표시 순서를 유지한다.
        return CheerType.entries.map { type ->
            val received = counts[type]
            ReceivedCheerResponse(
                type = type,
                count = received?.receivedCount ?: 0L,
                lastReceivedAt = received?.lastReceivedAt,
            )
        }.sortedByDescending { it.lastReceivedAt }
    }
}
