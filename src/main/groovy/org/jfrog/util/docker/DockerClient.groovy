/*
 * Copyright (C) 2015 JFrog Ltd.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.jfrog.util.docker

import groovy.json.JsonSlurper
import org.jfrog.util.docker.configurations.DockerFileBuilder
import org.jfrog.util.docker.filters.ContainerFilter
import org.jfrog.util.docker.http.ContentType
import org.jfrog.util.docker.http.DockerHttpClient
import org.jfrog.util.docker.http.DockerHttpResponse
import org.jfrog.util.docker.utils.TarArchive

/**
 * Created by matank on 12/21/2014.
 */
class DockerClient {

    def url
    DockerHttpClient client
    Map<String, Set<DockerImage>> images
    boolean isKeepAlive = true

    String apiVersion

    private final String contextName

    DockerRegistry dockerRegistry = null

    DockerClient(url) {
        if (url == null) {
            throw new NullPointerException("docker url cannot be null")
        }
        this.url = url
        client = new DockerHttpClient(this.url)
        apiVersion = version().ApiVersion
        images = [:]

        String dockerRegistryUser = System.getenv(DockerRegistry.DOCKER_REGISTRY_USER_ENV)
        String dockerRegistryPassword = System.getenv(DockerRegistry.DOCKER_REGISTRY_PASSWORD_ENV)
        if (dockerRegistryUser && dockerRegistryPassword) {
            dockerRegistry = new DockerRegistry(null, dockerRegistryUser, dockerRegistryPassword)
        }
    }

    DockerVolume volume() {
        return new DockerVolume(this)
    }

    DockerImage image() {
        return new DockerImage(this)
    }

    /**
     * Please use image() instead and set the parameters there
     */
    @Deprecated
    DockerImage getImage(String image, String tag = null, String repo = null, String registry = null) {
        DockerImage dockerImage = new DockerImage(this, image, tag, repo, registry)
        return dockerImage
    }

    /**
     * Get images from org.jfrog.qa.docker server.
     * @param isAll - if true, returns entire list of images, false, only current process
     * @return Map of all images, Image id as key, each key contain similar images.
     */
    Map<String, Set<DockerImage>> getImagesFromServer(boolean isAll = false) {
        Map<String, String> query = null
        if (isAll) query = [all: "1"]
        def images = get("/images/json", ContentType.JSON, query)

        Map<String, Set<DockerImage>> imagesToReturn = [:]
        for (Object image : images) {
            def imageId = image.Id
            if (!imagesToReturn.containsKey(imageId)) imagesToReturn.put(imageId, [])
            image.RepoTags.each {
                DockerImage dockerImage = new DockerImage(this)
                def nameParts = it.split("/")
                if (nameParts[0].contains(":") || nameParts[0].contains(".") || nameParts[0].contains("localhost")) {
                    dockerImage.registry = new DockerRegistry(nameParts[0])
                }
                if (nameParts.size() > 2) {
                    dockerImage.repo = nameParts[1..-2].join("/")
                }

                def a = nameParts[-1].split(":")
                dockerImage.image = a[0]
                a[1] ? (dockerImage.tag = a[1]) : (dockerImage.tag = "latest")

                imagesToReturn.get(imageId).add(dockerImage)
            }
        }

        return imagesToReturn
    }

    /**
     * Retrieve the list of all currently configured Docker networks on the local host
     * @return List of Docker networks currently configured locally
     */
    List<DockerNetwork> getAllNetworks() {
        def networks = get("/networks", ContentType.JSON)

        List<DockerNetwork> result = []
        for (Object network : networks) {
            result.add(new DockerNetwork(network.Id, network.Name))
        }

        return result
    }

    void addImageToImagesMap(DockerImage dockerImage) {
        def imageId = dockerImage.imageId == null ? dockerImage.inspect().Id : dockerImage.imageId
        if (!this.images.containsKey(imageId)) this.images.put(imageId, [])
        this.images.get(imageId).add(dockerImage)
    }

    boolean removeImageFromImagesMap(DockerImage dockerImage) {
        def imageId = dockerImage.imageId == null ? dockerImage.inspect().Id : dockerImage.imageId
        if (!(this.images.containsKey(imageId))) return false
        this.images.get(imageId).remove(dockerImage)
    }

    /**
     * Get Containers from server based on specific filter.
     * @return Map of all running containers.
     */
    Map<String, DockerContainer> getContainersFromServer(boolean isAll, ContainerFilter filters) {
        return getContainersFromServer(isAll, null, null, null, false, filters)
    }

    Map<String, DockerContainer> getContainersFromServer(boolean isAll = false, Integer limit = null, String sinceId = null, String beforeId = null, boolean isShowSizes = false, ContainerFilter filters = null) {
        Map<String, String> query = [:]
        if (isAll) query.put("all", "1")
        if (limit != null) query.put("limit", limit.toString())
        if (sinceId != null) query.put("since", sinceId)
        if (beforeId != null) query.put("before", beforeId)
        if (isShowSizes) query.put("sizes", "1")
        if (filters != null) query.put("filters", filters.toJson())

        def containers = get("/containers/json", ContentType.JSON, query)

        Map<String, DockerContainer> containersToReturn = [:]

        for (Object container : containers) {
            DockerContainer dockerContainer = new DockerContainer(this, container.Image, container.Id)
            containersToReturn.put(container.Names[0].substring(container.Names[0].lastIndexOf("/") + 1), new DockerContainer(this, container.Image, container.Id))
        }

        return containersToReturn
    }

    /**
     * Ping server if Docker service is available.
     * @return True if Docker service is up, otherwise false.
     */
    boolean ping() {
        def response;
        try {
            response = this.get(
                    "_ping",
                    ContentType.TEXT
            )
        }
        //Server is dead
        catch (Exception e) {
            return false
        }
        return response.equals("OK")
    }

    void close() {
        client.shutdown()
    }

    String getUri() {
        return client.uri.toString()
    }

    protected InputStream getInputStream(String path, Map query = [:]) {
        return client.getInputStream(cleanPath(path), query)
    }

    def <T> T get(String path, ContentType responseContentType = ContentType.ANY, Map query = [:],
                  def responseClass = null, Map headers = null) {
        get(path, query, responseContentType, responseClass, headers)
    }

    def <T> T get(String path, Map query, ContentType responseContentType = ContentType.ANY,
                  def responseClass = null, Map headers = null) {
        rest('GET', path, query, responseContentType, responseClass, ContentType.ANY, null, headers)
    }

    def <T> T delete(String path, Map query = null, ContentType responseContentType = ContentType.ANY,
                     def responseClass = null, Map addlHeaders = null) {
        rest('DELETE', path, query, responseContentType, responseClass, ContentType.TEXT, null, addlHeaders)
    }

    def <T> T post(String path, Map query = null, ContentType responseContentType = ContentType.ANY,
                   def responseClass = null, ContentType requestContentType = ContentType.JSON, requestBody = null, Map addlHeaders = null, long contentLength = -1) {
        rest('POST', path, query, responseContentType, responseClass, requestContentType, requestBody, addlHeaders, contentLength)
    }

    def <T> T put(String path, Map query = null, ContentType responseContentType = ContentType.ANY,
                  def responseClass = null, ContentType requestContentType = ContentType.JSON, requestBody = null, Map addlHeaders = null, long contentLength = -1) {
        rest('PUT', path, query, responseContentType, responseClass, requestContentType, requestBody, addlHeaders, contentLength)
    }

    /**
     * Binary archive helpers used by DockerContainer upload/download — returns DockerHttpResponse with stream data.
     */
    DockerHttpResponse putRaw(String path, Map query, Object body, ContentType requestContentType) {
        Map headers = keepAliveHeaders()
        return client.execute('PUT', cleanPath(path), query, ContentType.BINARY, requestContentType, body, headers, true)
    }

    DockerHttpResponse getRaw(String path, Map query) {
        Map headers = keepAliveHeaders()
        return client.execute('GET', cleanPath(path), query, ContentType.BINARY, ContentType.ANY, null, headers, true)
    }

    DockerHttpResponse postRaw(String path, Map query, Object body, ContentType requestContentType) {
        Map headers = keepAliveHeaders()
        return client.execute('POST', cleanPath(path), query, ContentType.BINARY, requestContentType, body, headers, true)
    }

    def cleanPath(path) {
        def fullpath = "${path}"
        if (!fullpath.startsWith('/')) {
            fullpath = "/${fullpath}"
        }
        return fullpath
    }

    private Map keepAliveHeaders() {
        Map allHeaders = [:]
        if (!isKeepAlive) {
            allHeaders.put("Connection", "close")
        }
        return allHeaders
    }

    private def <T> T rest(String method, String path, Map query = null, responseType = ContentType.ANY,
                           def responseClass, ContentType requestContentType = ContentType.JSON, requestBody = null, Map addlHeaders = null, long contentLength = -1) {
        Map allHeaders = addlHeaders ? addlHeaders.clone() : [:]
        if (!isKeepAlive) {
            allHeaders.put("Connection", "close")
        }

        Object body = requestBody
        ContentType effectiveResponseType = responseType as ContentType
        if (responseClass == String) {
            effectiveResponseType = ContentType.TEXT
        }

        // Legacy RESTClient JSON path parsed String bodies then re-encoded; keep JSON strings as-is.
        def result = client.execute(method, cleanPath(path), query, effectiveResponseType,
                requestContentType ?: ContentType.JSON, body, allHeaders, false)

        if (responseClass == String || effectiveResponseType == ContentType.TEXT) {
            return (result instanceof String) ? (T) result : (T) result?.toString()
        }
        return (T) result
    }

    def build(File dockerFile, String image, String tag = "latest", boolean quiet = false, boolean removeTempContainers = false, boolean noCache, String networkMode = "bridge") {
        TarArchive tarArchive = new TarArchive("${dockerFile.parent}/Dockerfile.tar")
        tarArchive.addFile(dockerFile)
        tarArchive.close()

        Map headers = [:]

        if (dockerRegistry) {
            headers = headers + ["X-Registry-Config": dockerRegistry.getXRegistryAuth(true)]
        }

        this.post(
                "build",
                ["dockerfile": "Dockerfile",
                 "t"         : "$image:$tag",
                 "q"         : "$quiet",
                 "rm"        : "$removeTempContainers",
                 "networkmode": "$networkMode",
                 "nocache"   : "$noCache"],
                ContentType.JSON,
                null,
                ContentType.BINARY,
                tarArchive.tarFile.bytes,
                headers,
                tarArchive.tarFile.size()
        )
    }

    def build(DockerFileBuilder dfb, String image, String tag = "latest", boolean quiet = false, boolean removeTempContainers = false, boolean noCache, String networkMode = "bridge") {
        TarArchive tarArchive = new TarArchive("${dfb.folder}/Dockerfile.tar")
        for (File file : dfb.folder.listFiles()) {
            if (file.name != "Dockerfile.tar") {
                tarArchive.addFile(file)
            }
        }
        tarArchive.close()

        Map headers = [:]

        if (dockerRegistry) {
            headers = headers + ["X-Registry-Config": dockerRegistry.getXRegistryAuth(true)]
        }

        String response = this.post(
                "build",
                ["dockerfile": "Dockerfile",
                 "t"         : "$image:$tag",
                 "q"         : "$quiet",
                 "rm"        : "$removeTempContainers",
                 "networkmode": "$networkMode",
                 "nocache"   : "$noCache"],
                ContentType.TEXT,
                null,
                ContentType.BINARY,
                tarArchive.tarFile.bytes,
                headers,
                tarArchive.tarFile.size()
        )

        List buildResponse = []

        response.eachLine {
            buildResponse.add(new JsonSlurper().parseText(it))
        }

        if (buildResponse.size() > 0 && buildResponse[-1].containsKey("error")) {
            buildResponse.each { line ->
                line.each { key, value ->
                    System.err.println value
                }
            }
            throw new RuntimeException(buildResponse[-1].get("error"))
        }

        return buildResponse
    }

    /**
     * Build image
     * @param dfb Can be either Dockerfile or File,
     * @param dockerImage Docker image to build
     * @param removeTempContainers Keep temp containers created during the build, default is false
     * @throws ClassCastException If dfb is not File or DockerFileBuilder ClassCastException will be thrown.
     */
    def build(
            def dfb, DockerImage dockerImage, boolean removeTempContainers = false, boolean noCache = false, String networkMode = "bridge") throws ClassCastException {
        if (dfb instanceof DockerFileBuilder || dfb instanceof File) {
            build(dfb, dockerImage.getFullImageName(false), dockerImage.tag, false, removeTempContainers, noCache, networkMode)
            return dockerImage
        } else {
            throw new ClassCastException("dfb object must be File or DockerFileBuilder")
        }
    }

    Map version() {
        get("version", ContentType.JSON)
    }

    boolean setKeepAlive() {
        this.isKeepAlive = true
    }

    boolean setConnectionClose() {
        this.isKeepAlive = false
    }

    DockerClient withCredentials(DockerRegistry dockerRegistry) {
        this.dockerRegistry = dockerRegistry
        return this
    }
}
