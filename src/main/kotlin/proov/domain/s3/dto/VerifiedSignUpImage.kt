package proov.domain.s3.dto

// 가입 전에 S3에서 실제 형식과 용량을 검사한 사진이다. 회원을 저장할 때 같은 사진의 소유권을 다시 확인한다.
class VerifiedSignUpImage private constructor(
    val imageId: String,
    val ownerHash: String,
) {
    companion object {
        fun of(
            imageId: String,
            ownerHash: String,
        ): VerifiedSignUpImage {
            return VerifiedSignUpImage(imageId, ownerHash)
        }
    }
}
