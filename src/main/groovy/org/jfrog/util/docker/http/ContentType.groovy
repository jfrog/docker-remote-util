package org.jfrog.util.docker.http

/**
 * Replaces groovyx.net.http.ContentType from legacy http-builder (RTAUT-9846).
 */
enum ContentType {
    ANY('*/*'),
    TEXT('text/plain'),
    JSON('application/json'),
    BINARY('application/octet-stream')

    final String mimeType

    ContentType(String mimeType) {
        this.mimeType = mimeType
    }

    @Override
    String toString() {
        mimeType
    }
}
