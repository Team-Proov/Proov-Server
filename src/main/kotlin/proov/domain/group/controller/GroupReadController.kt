package proov.domain.group.controller

import io.hypersistence.tsid.TSID
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import proov.domain.group.dto.response.GroupDetailResponse
import proov.domain.group.dto.response.GroupListResponse
import proov.domain.group.dto.response.GroupListStatus
import proov.domain.group.service.GroupReadService
import proov.global.common.response.ApiResponse
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

@Tag(name = "Group")
@RestController
@RequestMapping("/api/v1/groups")
class GroupReadController(
    private val groupReadService: GroupReadService,
) {
    @Operation(summary = "내 모임 목록 조회 API")
    @GetMapping
    fun getMyGroups(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @RequestParam(defaultValue = "ACTIVE") status: GroupListStatus,
        @RequestParam(defaultValue = "0") @Min(0) page: Int,
        @RequestParam(defaultValue = "20") @Min(1) @Max(50) size: Int,
    ): ResponseEntity<ApiResponse<GroupListResponse>> {
        return ApiResponse.ok(groupReadService.getMyGroups(userId, status, page, size))
    }

    @Operation(summary = "참여한 모임 상세 조회 API")
    @GetMapping("/{groupId}")
    fun getGroupDetail(
        @AuthenticationPrincipal(expression = "subject") userId: String,
        @PathVariable groupId: String,
    ): ResponseEntity<ApiResponse<GroupDetailResponse>> {
        if (!TSID.isValid(groupId)) {
            throw CustomException(ErrorCode.INVALID_INPUT)
        }

        return ApiResponse.ok(groupReadService.getGroupDetail(userId, groupId))
    }
}
