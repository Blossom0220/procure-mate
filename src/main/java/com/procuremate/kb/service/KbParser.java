package com.procuremate.kb.service;

import com.procuremate.common.error.BizException;
import com.procuremate.common.error.ErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.reader.tika.TikaDocumentReader;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 文档正文解析（docs/04 4.6：{@code TikaDocumentReader}）。
 *
 * <p>支持格式：pdf、docx、doc、xlsx、ppt/pptx、txt、md、html。Tika 的
 * {@code AutoDetectParser} 按内容嗅探，不看扩展名，所以这里只做**入口白名单**校验
 * （避免用户上传 .exe 浪费一次解析），真正的格式判定交给 Tika。
 *
 * <p>为什么不直接用 {@code Files} 读 txt：一条链路处理所有格式，少一个分支就少一处
 * 编码坑（Windows 下 .txt 常是 GBK）。Tika 会按 BOM 与探测结果选择字符集。
 */
@Slf4j
@Component
public class KbParser {

    /** 入口白名单，与 docs/03 3.12 的限制保持一致并补上纯文本类。 */
    private static final Set<String> ALLOWED_EXTENSIONS = Set.of(
            "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md", "html", "htm", "csv");

    /**
     * 从字节流抽取纯文本。
     *
     * @param bytes    文件内容
     * @param fileName 原始文件名，仅用于取扩展名与错误信息
     * @return 正文；空白文档返回空串（由调用方判定是否 80001）
     * @throws BizException {@code 80003} 格式不支持，{@code 80001} 解析失败
     */
    public String parse(byte[] bytes, String fileName) {
        if (bytes == null || bytes.length == 0) {
            throw new BizException(ErrorCode.DOC_PARSE_FAILED, "文件内容为空", null);
        }
        String extension = extensionOf(fileName);
        if (!supports(fileName)) {
            throw new BizException(ErrorCode.FILE_TYPE_UNSUPPORTED,
                    "不支持的文件格式: " + extension, null);
        }
        Resource resource = new ByteArrayResource(bytes) {
            @Override
            public String getFilename() {
                return fileName == null ? "document" : fileName;
            }
        };
        try {
            List<Document> documents = new TikaDocumentReader(resource).get();
            StringBuilder text = new StringBuilder();
            for (Document document : documents) {
                String content = document.getText();
                if (content != null && !content.isBlank()) {
                    if (!text.isEmpty()) {
                        text.append("\n\n");
                    }
                    text.append(normalize(content));
                }
            }
            return text.toString();
        } catch (BizException e) {
            throw e;
        } catch (RuntimeException e) {
            log.warn("文档解析失败: file={}, err={}", fileName, e.toString());
            throw new BizException(ErrorCode.DOC_PARSE_FAILED,
                    "文档解析失败: " + e.getMessage(), null);
        }
    }

    /**
     * 归一化：统一换行、压掉连续空行、去掉行尾空白。
     *
     * <p>不压缩行内空格——表格转文本后靠空格对齐，压了反而看不懂。
     */
    static String normalize(String text) {
        return text.replace("\r\n", "\n")
                .replace('\r', '\n')
                .replaceAll("[\\t\\x0B\\f]", " ")
                .replaceAll(" {2,}(?=\\S)", " ")
                .replaceAll("\n{3,}", "\n\n")
                .strip();
    }

    private static String extensionOf(String fileName) {
        if (fileName == null) {
            return null;
        }
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            return null;
        }
        return fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    /**
     * 扩展名是否在白名单内。
     *
     * <p>抽出来给 {@code KbService#upload} 用：上传时先挡一次，避免把 .exe 存进
     * 对象存储再异步解析失败（那样用户要等到轮询才知道失败，且 MinIO 里留下垃圾）。
     * 无扩展名按支持处理——Tika 靠内容嗅探，可能是一份没后缀的 txt。
     */
    public static boolean supports(String fileName) {
        String extension = extensionOf(fileName);
        return extension == null || ALLOWED_EXTENSIONS.contains(extension);
    }
}
