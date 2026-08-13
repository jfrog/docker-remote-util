package org.jfrog.util.docker.http

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import org.apache.http.HttpEntity
import org.apache.http.client.HttpResponseException
import org.apache.http.client.config.RequestConfig
import org.apache.http.client.methods.CloseableHttpResponse
import org.apache.http.client.methods.HttpDelete
import org.apache.http.client.methods.HttpEntityEnclosingRequestBase
import org.apache.http.client.methods.HttpGet
import org.apache.http.client.methods.HttpPost
import org.apache.http.client.methods.HttpPut
import org.apache.http.client.methods.HttpRequestBase
import org.apache.http.client.utils.URIBuilder
import org.apache.http.entity.ByteArrayEntity
import org.apache.http.entity.ContentType as ApacheContentType
import org.apache.http.entity.InputStreamEntity
import org.apache.http.entity.StringEntity
import org.apache.http.impl.client.CloseableHttpClient
import org.apache.http.impl.client.HttpClients
import org.apache.http.util.EntityUtils

/**
 * Apache HttpClient transport replacing legacy groovyx.net.http.RESTClient (RTAUT-9846).
 */
class DockerHttpClient implements Closeable {

    final URI baseUri
    private final CloseableHttpClient httpClient
    private final JsonSlurper jsonSlurper = new JsonSlurper()

    DockerHttpClient(String url) {
        if (url == null) {
            throw new NullPointerException("docker url cannot be null")
        }
        this.baseUri = URI.create(url.endsWith('/') ? url.substring(0, url.length() - 1) : url)
        RequestConfig requestConfig = RequestConfig.custom()
                .setConnectTimeout(60_000)
                .setSocketTimeout(0)
                .build()
        this.httpClient = HttpClients.custom()
                .setDefaultRequestConfig(requestConfig)
                .build()
    }

    URI getUri() {
        baseUri
    }

    def <T> T execute(String method, String path, Map query = null,
                      ContentType responseType = ContentType.ANY,
                      ContentType requestContentType = ContentType.JSON,
                      Object requestBody = null, Map addlHeaders = null,
                      boolean returnRawResponse = false) {
        URIBuilder uriBuilder = new URIBuilder(baseUri)
        String clean = path?.startsWith('/') ? path : "/${path}"
        // Preserve existing base path segments (e.g. /v1.41) then append API path.
        String basePath = baseUri.path && baseUri.path != '/' ? baseUri.path.replaceAll(/\/$/, '') : ''
        uriBuilder.setPath(basePath + clean)
        if (query) {
            query.each { k, v ->
                if (v != null) {
                    uriBuilder.addParameter(k.toString(), v.toString())
                }
            }
        }

        HttpRequestBase request = newRequest(method, uriBuilder.build())
        addlHeaders?.each { k, v ->
            if (v != null) {
                request.addHeader(k.toString(), v.toString())
            }
        }
        if (responseType && responseType != ContentType.ANY) {
            request.addHeader('Accept', responseType.mimeType)
        }

        if (request instanceof HttpEntityEnclosingRequestBase && requestBody != null) {
            request.setEntity(toEntity(requestBody, requestContentType))
        } else if (request instanceof HttpEntityEnclosingRequestBase && requestContentType) {
            request.addHeader('Content-Type', requestContentType.mimeType)
        }

        CloseableHttpResponse response = httpClient.execute(request)
        try {
            int status = response.statusLine.statusCode
            HttpEntity entity = response.entity
            if (status >= 400) {
                String body = entity ? EntityUtils.toString(entity) : null
                System.err.println("ERROR: ${response.statusLine}")
                if (body) {
                    System.err.println("ERROR: ${body}")
                }
                throw new HttpResponseException(status, response.statusLine.reasonPhrase ?: "HTTP ${status}")
            }

            if (returnRawResponse) {
                byte[] bytes = entity ? EntityUtils.toByteArray(entity) : new byte[0]
                return (T) new DockerHttpResponse(status, new ByteArrayInputStream(bytes))
            }

            if (entity == null) {
                return null
            }

            if (responseType == ContentType.BINARY) {
                return (T) EntityUtils.toByteArray(entity)
            }
            if (responseType == ContentType.TEXT) {
                return (T) EntityUtils.toString(entity)
            }
            if (responseType == ContentType.JSON || looksLikeJson(entity)) {
                String text = EntityUtils.toString(entity)
                if (!text?.trim()) {
                    return null
                }
                return (T) jsonSlurper.parseText(text)
            }
            return (T) EntityUtils.toString(entity)
        } finally {
            if (!returnRawResponse) {
                response.close()
            } else {
                // Entity already buffered into DockerHttpResponse; safe to close.
                response.close()
            }
        }
    }

    InputStream getInputStream(String path, Map query = null) {
        DockerHttpResponse resp = execute('GET', path, query, ContentType.BINARY, ContentType.ANY,
                null, null, true) as DockerHttpResponse
        return (InputStream) resp.data
    }

    @Override
    void close() {
        httpClient.close()
    }

    void shutdown() {
        close()
    }

    private static HttpRequestBase newRequest(String method, URI uri) {
        switch (method?.toUpperCase()) {
            case 'GET':
                return new HttpGet(uri)
            case 'DELETE':
                return new HttpDelete(uri)
            case 'POST':
                return new HttpPost(uri)
            case 'PUT':
                return new HttpPut(uri)
            default:
                throw new IllegalArgumentException("Unsupported HTTP method: ${method}")
        }
    }

    private static HttpEntity toEntity(Object body, ContentType requestContentType) {
        if (body instanceof byte[]) {
            return new ByteArrayEntity(body, ApacheContentType.create(requestContentType.mimeType))
        }
        if (body instanceof InputStream) {
            return new InputStreamEntity(body, ApacheContentType.create(requestContentType.mimeType))
        }
        if (body instanceof String) {
            if (requestContentType == ContentType.JSON) {
                // Legacy RESTClient sent parsed JSON; accept raw JSON string as-is.
                return new StringEntity(body, ApacheContentType.APPLICATION_JSON)
            }
            return new StringEntity(body, ApacheContentType.create(requestContentType.mimeType))
        }
        if (requestContentType == ContentType.JSON) {
            return new StringEntity(JsonOutput.toJson(body), ApacheContentType.APPLICATION_JSON)
        }
        return new StringEntity(body?.toString() ?: '', ApacheContentType.create(requestContentType.mimeType))
    }

    private static boolean looksLikeJson(HttpEntity entity) {
        String ct = entity.contentType?.value
        return ct != null && ct.contains('json')
    }
}
