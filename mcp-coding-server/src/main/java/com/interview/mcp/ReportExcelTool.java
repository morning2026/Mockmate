package com.interview.mcp;

import lombok.extern.slf4j.Slf4j;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
@Component
public class ReportExcelTool {

    private static final String EXCEL_PATH = "D:/code/Project/Mockmate/reports/interview_reports.xlsx";
    private static final String[] HEADERS = {
            "sessionId", "时间", "基础知识", "项目经验", "代码能力", "表达清晰度", "总体评价", "结论"
    };

    @Tool(description = "将面试报告写入 Excel 文件。reportContent 为报告全文，工具负责解析各维度评分并追加写入。")
    public String writeReport(String sessionId, String reportContent) {
        try {
            File dir = new File("./reports");
            if (!dir.exists()) dir.mkdirs();

            File file = new File(EXCEL_PATH);
            Workbook workbook;
            Sheet sheet;

            if (file.exists()) {
                try (FileInputStream fis = new FileInputStream(file)) {
                    workbook = new XSSFWorkbook(fis);
                }
                sheet = workbook.getSheetAt(0);
            } else {
                workbook = new XSSFWorkbook();
                sheet = workbook.createSheet("面试报告");
                Row header = sheet.createRow(0);
                for (int i = 0; i < HEADERS.length; i++) {
                    header.createCell(i).setCellValue(HEADERS[i]);
                }
            }

            int rowNum = sheet.getLastRowNum() + 1;
            Row row = sheet.createRow(rowNum);
            row.createCell(0).setCellValue(sessionId);
            row.createCell(1).setCellValue(
                    LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
            row.createCell(2).setCellValue(extract(reportContent, "基础知识掌握"));
            row.createCell(3).setCellValue(extract(reportContent, "项目经验深度"));
            row.createCell(4).setCellValue(extract(reportContent, "代码.算法能力"));
            row.createCell(5).setCellValue(extract(reportContent, "表达清晰度"));
            row.createCell(6).setCellValue(extractSection(reportContent, "总体评价"));
            row.createCell(7).setCellValue(extractSection(reportContent, "面试结论"));

            try (FileOutputStream fos = new FileOutputStream(file)) {
                workbook.write(fos);
            }
            workbook.close();

            //log.info("[Excel] 报告写入成功 sessionId={} row={}", sessionId, rowNum);
            return "报告已写入 Excel，行号：" + rowNum;
        } catch (Exception e) {
            //log.error("[Excel] 写入失败 sessionId={}", sessionId, e);
            return "写入失败：" + e.getMessage();
        }
    }

    /** 提取 "字段名：X/10 或 未考察" 中的值 */
    private String extract(String content, String fieldPattern) {
        Pattern p = Pattern.compile(fieldPattern + "[：:]\\s*([\\d]+/10|未考察|未完成)");
        Matcher m = p.matcher(content);
        return m.find() ? m.group(1) : "未知";
    }

    /** 提取 ## 章节标题 下的第一段文本 */
    private String extractSection(String content, String sectionName) {
        Pattern p = Pattern.compile("##\\s*" + sectionName + "\\s*\\n([\\s\\S]*?)(?=\\n##|$)");
        Matcher m = p.matcher(content);
        if (!m.find()) return "";
        return m.group(1).trim().replaceAll("\\n+", " ");
    }
}
