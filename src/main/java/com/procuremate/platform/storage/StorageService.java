package com.procuremate.platform.storage;

import io.minio.GetObjectArgs;
import io.minio.GetPresignedObjectUrlArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.http.Method;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.util.concurrent.TimeUnit;

/**
 * 对象存储门面。所有文件读写都走这里，业务代码不直接依赖 MinioClient。
 */
@Service
public class StorageService {

    private final MinioClient client;
    private final String bucket;

    public StorageService(MinioClient client, @Value("${app.storage.bucket}") String bucket) {
        this.client = client;
        this.bucket = bucket;
    }

    /**
     * 上传。
     *
     * @param objectKey 形如 {@code kb/2026/12/uuid.pdf}
     * @return objectKey
     */
    public String put(String objectKey, InputStream stream, long size, String contentType) {
        try {
            client.putObject(PutObjectArgs.builder()
                    .bucket(bucket)
                    .object(objectKey)
                    .stream(stream, size, -1)
                    .contentType(contentType == null ? "application/octet-stream" : contentType)
                    .build());
            return objectKey;
        } catch (Exception e) {
            throw new IllegalStateException("文件上传失败: " + objectKey, e);
        }
    }

    /**
     * 生成临时下载地址。ONLYOFFICE 与前端预览都用它，默认 5 分钟。
     */
    public String presignedGetUrl(String objectKey, int minutes) {
        try {
            return client.getPresignedObjectUrl(GetPresignedObjectUrlArgs.builder()
                    .method(Method.GET)
                    .bucket(bucket)
                    .object(objectKey)
                    .expiry(minutes, TimeUnit.MINUTES)
                    .build());
        } catch (Exception e) {
            throw new IllegalStateException("生成下载地址失败: " + objectKey, e);
        }
    }

    /**
     * 按对象键读回原始字节。
     *
     * <p>知识库重建要用它：{@code kb_document} 不存正文，只有 {@code file_id}，
     * 重新切片必须回 MinIO 拉一次原文件。
     *
     * @return 调用方负责关闭
     */
    public java.io.InputStream get(String objectKey) {
        try {
            return client.getObject(GetObjectArgs.builder()
                    .bucket(bucket)
                    .object(objectKey)
                    .build());
        } catch (Exception e) {
            throw new IllegalStateException("文件下载失败: " + objectKey, e);
        }
    }

    public void remove(String objectKey) {
        try {
            client.removeObject(RemoveObjectArgs.builder()
                    .bucket(bucket)
                    .object(objectKey)
                    .build());
        } catch (Exception e) {
            throw new IllegalStateException("文件删除失败: " + objectKey, e);
        }
    }
}
