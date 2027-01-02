package com.examsystem.modules.importjob;

import com.examsystem.common.ExcelCellHelper;
import org.apache.poi.ss.usermodel.DataValidation;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.util.CellRangeAddressList;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;

final class QuestionImportWorkbooks {

    private static final String[] TEMPLATE_HINTS = {
            "必填，同一题库下名称唯一", "选填，必须属于本行分类", "单选、多选、判断或解答题",
            "必填，纯文本，可换行", "单选和多选必填", "单选和多选必填",
            "选填，选项须连续", "选填，选项须连续", "单选 A，多选 A,C，判断 正确或错误，解答题填参考答案",
            "选填，纯文本，可换行", "简单、中等或困难，留空默认为中等", "大于 0，最多两位小数，留空默认为 1",
            "仅解答题可填。每行一个额外答案，匹配任意一个即可得分"
    };

    private QuestionImportWorkbooks() {
    }

    static byte[] template() {
        try (Workbook workbook = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet("题目");
            Row header = sheet.createRow(0);
            sheet.createFreezePane(0, 1);
            var helper = sheet.getDataValidationHelper();
            for (int i = 0; i < QuestionImportParser.STANDARD_HEADERS.size(); i++) {
                header.createCell(i).setCellValue(QuestionImportParser.STANDARD_HEADERS.get(i));
                sheet.setColumnWidth(i, (i == 3 || i == 9 ? 48 : 19) * 256);
                var cells = new CellRangeAddressList(1, QuestionImportParser.MAX_ROWS, i, i);
                var constraint = i == 2 ? helper.createExplicitListConstraint(new String[]{"单选", "多选", "判断", "解答题"})
                        : i == 10 ? helper.createExplicitListConstraint(new String[]{"简单", "中等", "困难"})
                        : helper.createCustomConstraint("TRUE");
                DataValidation rule = helper.createValidation(constraint, cells);
                rule.createPromptBox(QuestionImportParser.STANDARD_HEADERS.get(i), TEMPLATE_HINTS[i]);
                rule.setShowPromptBox(true);
                sheet.addValidationData(rule);
            }
            workbook.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to generate template", e);
        }
    }

    static byte[] errors(List<Map<String, Object>> errorRows) {
        try (Workbook workbook = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet("errors");
            Row header = sheet.createRow(0);
            header.createCell(0).setCellValue("sheetName");
            header.createCell(1).setCellValue("rowNum");
            header.createCell(2).setCellValue("errorType");
            header.createCell(3).setCellValue("field");
            header.createCell(4).setCellValue("stemSummary");
            header.createCell(5).setCellValue("message");
            int rowIdx = 1;
            for (Map<String, Object> error : errorRows) {
                Row row = sheet.createRow(rowIdx++);
                row.createCell(0).setCellValue(ExcelCellHelper.sanitize(stringOrEmpty(error.get("sheetName"))));
                row.createCell(1).setCellValue(error.get("rowNum") instanceof Number n ? n.intValue() : 0);
                row.createCell(2).setCellValue(ExcelCellHelper.sanitize(stringOrEmpty(error.get("errorType"))));
                row.createCell(3).setCellValue(ExcelCellHelper.sanitize(stringOrEmpty(error.get("field"))));
                row.createCell(4).setCellValue(ExcelCellHelper.sanitize(stringOrEmpty(error.get("stemSummary"))));
                row.createCell(5).setCellValue(ExcelCellHelper.sanitize(stringOrEmpty(error.get("message"))));
            }
            workbook.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to generate error report", e);
        }
    }

    private static String stringOrEmpty(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
