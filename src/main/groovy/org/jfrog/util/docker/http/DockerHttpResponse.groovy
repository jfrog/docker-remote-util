package org.jfrog.util.docker.http

/**
 * Minimal response wrapper replacing HttpResponseDecorator for archive get/put paths.
 */
class DockerHttpResponse {
    final int status
    final Object data

    DockerHttpResponse(int status, Object data) {
        this.status = status
        this.data = data
    }

    Object getData() {
        data
    }
}
