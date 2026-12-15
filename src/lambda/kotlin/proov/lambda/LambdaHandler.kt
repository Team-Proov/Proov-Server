package proov.lambda

import com.amazonaws.serverless.proxy.internal.LambdaContainerHandler
import com.amazonaws.serverless.proxy.model.AwsProxyResponse
import com.amazonaws.serverless.proxy.model.HttpApiV2ProxyRequest
import com.amazonaws.serverless.proxy.spring.SpringBootLambdaContainerHandler
import com.amazonaws.serverless.proxy.spring.SpringBootProxyHandlerBuilder
import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.RequestStreamHandler
import proov.ProovServerApplication
import java.io.InputStream
import java.io.OutputStream

class LambdaHandler : RequestStreamHandler {
    override fun handleRequest(
        input: InputStream,
        output: OutputStream,
        context: Context,
    ) {
        // HTTP API v2 이벤트를 기존 MVC와 Security 필터로 넘긴다. 실행 환경 안에서는 같은 컨테이너를 재사용한다.
        container.proxyStream(input, output, context)
    }

    companion object {
        private val container by lazy { createContainer(ProovServerApplication::class.java) }

        fun createContainer(
            application: Class<*>,
        ): SpringBootLambdaContainerHandler<HttpApiV2ProxyRequest, AwsProxyResponse> {
            // charset이 없는 정적 텍스트도 UTF-8로 읽어 JavaScript와 CSS의 원문을 보존한다.
            LambdaContainerHandler.getContainerConfig().defaultContentCharset = Charsets.UTF_8.name()

            return SpringBootProxyHandlerBuilder<HttpApiV2ProxyRequest>()
                .defaultHttpApiV2Proxy()
                .springBootApplication(application)
                .servletApplication()
                .buildAndInitialize()
        }
    }
}
