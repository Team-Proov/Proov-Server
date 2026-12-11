package proov.domain.cheer.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import proov.domain.cheer.dto.request.SendCheerRequest
import proov.domain.cheer.dto.response.CheerSentResponse
import proov.domain.cheer.dto.response.MyPromiseCheerResponse
import proov.domain.cheer.dto.response.ReceivedCheerResponse
import proov.domain.cheer.entity.Cheer
import proov.domain.cheer.repository.CheerRepository
import proov.domain.cheer.repository.ReceivedCheerCount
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
            Cheer.createForPromise(senderId, promiseId, request.type)
        } else {
            val verification = cheerRepository.findVerificationForCheer(verificationId, promiseId)
                ?: throw CustomException(ErrorCode.RESOURCE_NOT_FOUND)
            Cheer.createForVerification(senderId, verification, request.type)
        }

        return CheerSentResponse(cheerRepository.save(cheer).id)
    }

    @Transactional(readOnly = true)
    fun getMyPromiseCheer(
        userId: String,
        promiseId: String,
    ): MyPromiseCheerResponse {
        return cheerRepository.findMyPromiseCheer(userId, promiseId)
            ?: throw CustomException(ErrorCode.RESOURCE_NOT_FOUND)
    }

    @Transactional(
        readOnly = true,
        isolation = Isolation.REPEATABLE_READ,
    )
    fun getReceivedCheers(
        userId: String,
        promiseId: String?,
    ): List<ReceivedCheerResponse> {
        if (promiseId != null && cheerRepository.findVisiblePromiseOwnerId(userId, promiseId) != userId) {
            throw CustomException(ErrorCode.RESOURCE_NOT_FOUND)
        }

        return summarizeReceivedCheers(userId, promiseId)
    }

    @Transactional(
        readOnly = true,
        isolation = Isolation.REPEATABLE_READ,
    )
    fun getPromiseReceivedCheers(
        viewerId: String,
        promiseId: String,
    ): List<ReceivedCheerResponse> {
        // 같은 스냅샷에서 모임 참여 여부를 확인하고 해당 공약에 받은 응원만 집계한다.
        val ownerId = cheerRepository.findVisiblePromiseOwnerId(viewerId, promiseId)
            ?: throw CustomException(ErrorCode.RESOURCE_NOT_FOUND)

        return summarizeReceivedCheers(ownerId, promiseId)
    }

    private fun summarizeReceivedCheers(
        ownerId: String,
        promiseId: String?,
    ): List<ReceivedCheerResponse> {
        // 받은 종류만 표시한다. 마지막 수신 시각이 같으면 앱의 종류 표시 순서를 따른다.
        return cheerRepository.countReceivedByType(ownerId, promiseId)
            .sortedWith(compareByDescending<ReceivedCheerCount> { it.lastReceivedAt }.thenBy { it.type })
            .map {
                ReceivedCheerResponse(it.type, it.receivedCount, it.lastReceivedAt)
            }
    }
}
