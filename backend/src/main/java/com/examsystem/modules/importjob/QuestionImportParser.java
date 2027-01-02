package com.examsystem.modules.importjob;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.modules.importjob.QuestionRowParser.Format;
import com.examsystem.modules.importjob.QuestionRowParser.ParsedRow;
import org.apache.poi.openxml4j.exceptions.InvalidFormatException;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.examsystem.modules.importjob.QuestionWorkbookReader.cellValue;

/**
 * Parses question-import workbooks. Supports three header layouts:
 * <ul>
 *   <li>Legacy bank: 一级科目 / 题型 / 题目内容 / 正确答案（题干与选项写在同一格）</li>
 *   <li>Standard: 分类 / 题干 / 选项A–D（需求分析 §7.3）</li>
 *   <li>JSON columns: type / stem / options / standardAnswer / difficulty</li>
 * </ul>
 */
final class QuestionImportParser {

    static final int MAX_ROWS = 1000;

    static final List<String> STANDARD_HEADERS = List.of("分类", "知识点", "题型", "题干", "选项A", "选项B",
            "选项C", "选项D", "正确答案", "解析", "难度", "分值", "等价答案");
    private static final List<String> LEGACY_HEADERS = List.of("一级科目", "二级科目", "三级科目", "题型", "难易度",
            "题目内容", "正确答案", "答案选项数量", "试题类型");
    private static final List<String> JSON_HEADERS = List.of("type", "stem", "options", "standardAnswer", "difficulty");

    private QuestionImportParser() {
    }

    static ParseResult parse(InputStream inputStream) {
        try (XSSFWorkbook workbook = new XSSFWorkbook(inputStream)) {
            QuestionWorkbookReader.rejectActiveContent(workbook);
            if (workbook.getNumberOfSheets() == 0) {
                throw BusinessException.of(ErrorCode.IMP_FILE_INVALID, "Excel 文件为空", 422);
            }
            List<Map<String, Object>> validRows = new ArrayList<>();
            List<Map<String, Object>> errorRows = new ArrayList<>();
            Format layout = null;

            for (int s = 0; s < workbook.getNumberOfSheets(); s++) {
                Sheet sheet = workbook.getSheetAt(s);
                if (sheet == null || sheet.getPhysicalNumberOfRows() == 0) {
                    continue;
                }
                Row headerRow = sheet.getRow(0);
                Format format = detectFormat(headerRow);
                if (format == Format.UNKNOWN || (layout != null && layout != format)) {
                    throw BusinessException.of(ErrorCode.IMP_FILE_INVALID, "工作表「" + sheet.getSheetName()
                            + "」表头不正确，请核对名称及顺序并统一使用同一模板", 422);
                }
                layout = format;
                parseSheet(sheet, format, columnIndex(headerRow), validRows, errorRows);
            }

            if (layout == null) {
                throw BusinessException.of(ErrorCode.IMP_FILE_INVALID,
                        "表头不正确。请使用系统模板，或历史题库模板（一级科目、题型、题目内容、正确答案）", 422);
            }
            if (validRows.isEmpty() && errorRows.isEmpty()) {
                throw BusinessException.of(ErrorCode.IMP_FILE_INVALID, "Excel 没有可导入的题目行", 422);
            }

            Map<String, Object> preview = new LinkedHashMap<>();
            preview.put("templateVersion", layout.name());
            preview.put("validRows", validRows);
            preview.put("errorRows", errorRows);
            return new ParseResult(validRows.size(), errorRows.size(), preview);
        } catch (BusinessException e) {
            throw e;
        } catch (IOException | InvalidFormatException | RuntimeException e) {
            throw BusinessException.of(ErrorCode.IMP_FILE_INVALID, "Excel 解析失败", 422);
        }
    }

    private static void parseSheet(
            Sheet sheet,
            Format format,
            Map<String, Integer> columns,
            List<Map<String, Object>> validRows,
            List<Map<String, Object>> errorRows
    ) {
        for (int i = 1; i <= sheet.getLastRowNum(); i++) {
            Row row = sheet.getRow(i);
            if (row == null) {
                continue;
            }
            QuestionWorkbookReader.rejectFormulas(row);
            if (QuestionRowParser.isEmptyRow(row, columns)) {
                continue;
            }
            if (i == 1 && format == Format.LEGACY_BANK && QuestionRowParser.isInstructionRow(row, columns)) {
                continue;
            }
            if (validRows.size() + errorRows.size() >= MAX_ROWS) {
                throw BusinessException.of(ErrorCode.IMP_ROW_LIMIT_EXCEEDED, "超过 1000 行数据限制", 422);
            }
            ParsedRow parsed = QuestionRowParser.parse(row, columns, format);
            if (parsed.errors().isEmpty()) {
                validRows.add(validRecord(sheet.getSheetName(), i + 1, parsed));
            } else {
                var error = errorRecord(sheet.getSheetName(), i + 1, parsed.errors());
                String stem = QuestionRowParser.stem(row, columns);
                error.put("stemSummary", QuestionContentFingerprint.stemSummary(stem));
                errorRows.add(error);
            }
        }
    }

    private static Format detectFormat(Row headerRow) {
        if (headerRow == null) {
            return Format.UNKNOWN;
        }
        List<String> names = new ArrayList<>();
        for (int i = 0; i < headerRow.getLastCellNum(); i++) {
            names.add(normalizeHeader(cellValue(headerRow, i)));
        }
        if (names.equals(STANDARD_HEADERS) || names.equals(STANDARD_HEADERS.subList(0, 12))) {
            return Format.STANDARD;
        }
        if (names.equals(LEGACY_HEADERS)) {
            return Format.LEGACY_BANK;
        }
        if (names.equals(JSON_HEADERS)) {
            return Format.JSON_COLUMNS;
        }
        return Format.UNKNOWN;
    }

    private static Map<String, Integer> columnIndex(Row headerRow) {
        Map<String, Integer> cols = new LinkedHashMap<>();
        if (headerRow == null) {
            return cols;
        }
        short last = headerRow.getLastCellNum();
        for (int i = 0; i < last; i++) {
            String name = normalizeHeader(cellValue(headerRow, i));
            if (!name.isEmpty()) {
                cols.put(name, i);
            }
        }
        if (cols.containsKey("难度") && !cols.containsKey("难易度")) {
            cols.put("难易度", cols.get("难度"));
        }
        if (cols.containsKey("难易度") && !cols.containsKey("难度")) {
            cols.put("难度", cols.get("难易度"));
        }
        return cols;
    }

    private static String normalizeHeader(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replace(" ", "").replace("\u3000", "").trim();
    }

    private static Map<String, Object> errorRecord(String sheetName, int rowNum, List<String> errors) {
        Map<String, Object> errorRow = new LinkedHashMap<>();
        errorRow.put("sheetName", sheetName);
        errorRow.put("rowNum", rowNum);
        errorRow.put("errorType", "validation");
        errorRow.put("field", inferField(errors));
        errorRow.put("message", String.join("; ", errors));
        return errorRow;
    }

    private static String inferField(List<String> errors) {
        String joined = String.join(";", errors);
        if (joined.contains("题干") || joined.contains("题目内容") || joined.contains("stem")) {
            return "stem";
        }
        if (joined.contains("题型") || joined.contains("type")) {
            return "type";
        }
        if (joined.contains("答案") || joined.contains("standardAnswer")) {
            return "standardAnswer";
        }
        if (joined.contains("选项") || joined.contains("options")) {
            return "options";
        }
        if (joined.contains("分类") || joined.contains("科目")) {
            return "category";
        }
        if (joined.contains("知识点")) {
            return "knowledgePoint";
        }
        if (joined.contains("分值")) {
            return "defaultScore";
        }
        if (joined.contains("难度") || joined.contains("难易度") || joined.contains("difficulty")) {
            return "difficulty";
        }
        if (joined.contains("解析")) {
            return "explanation";
        }
        return "row";
    }

    private static Map<String, Object> validRecord(String sheetName, int rowNum, ParsedRow parsed) {
        Map<String, Object> validRow = new LinkedHashMap<>();
        validRow.put("sheetName", sheetName);
        validRow.put("rowNum", rowNum);
        validRow.put("type", parsed.type());
        validRow.put("stem", parsed.stem());
        validRow.put("options", parsed.options());
        validRow.put("standardAnswer", parsed.standardAnswer());
        validRow.put("difficulty", parsed.difficulty());
        if (parsed.categoryName() != null) {
            validRow.put("categoryName", parsed.categoryName());
        }
        if (parsed.knowledgePointName() != null) {
            validRow.put("knowledgePointName", parsed.knowledgePointName());
        }
        if (parsed.explanation() != null) {
            validRow.put("explanation", parsed.explanation());
        }
        if (parsed.defaultScore() != null) {
            validRow.put("defaultScore", parsed.defaultScore());
        }
        return validRow;
    }

    record ParseResult(int importableCount, int errorCount, Map<String, Object> preview) {
    }
}
