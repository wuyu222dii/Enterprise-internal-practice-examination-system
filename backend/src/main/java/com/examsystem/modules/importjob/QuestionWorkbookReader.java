package com.examsystem.modules.importjob;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import org.apache.poi.openxml4j.exceptions.InvalidFormatException;
import org.apache.poi.openxml4j.opc.TargetMode;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.util.Locale;

final class QuestionWorkbookReader {

    private QuestionWorkbookReader() {
    }

    private static BusinessException unsafeFile() {
        return BusinessException.of(ErrorCode.IMP_FILE_INVALID, "只允许纯文本 .xlsx，禁止公式、宏、外部链接和嵌入对象", 422);
    }

    static void rejectActiveContent(XSSFWorkbook workbook) throws InvalidFormatException {
        if (!"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"
                .equals(workbook.getPackagePart().getContentType()) || !workbook.getExternalLinksTable().isEmpty()) {
            throw unsafeFile();
        }
        for (var part : workbook.getPackage().getParts()) {
            if (part.isRelationshipPart()) {
                continue;
            }
            String path = part.getPartName().getName().toLowerCase(Locale.ROOT);
            if (path.contains("vbaproject") || path.startsWith("/xl/embeddings/") || path.startsWith("/xl/media/")
                    || path.startsWith("/xl/externallinks/") || path.startsWith("/xl/macrosheets/")) {
                throw unsafeFile();
            }
            for (var link : part.getRelationships()) {
                if (link.getTargetMode() == TargetMode.EXTERNAL) {
                    throw unsafeFile();
                }
            }
        }
    }

    static void rejectFormulas(Row row) {
        // Check cells outside the template as well.
        for (Cell cell : row) {
            if (cell.getCellType() == CellType.FORMULA) {
                throw unsafeFile();
            }
        }
    }

    static String cellValue(Row row, int col) {
        Cell cell = row.getCell(col);
        if (cell == null) {
            return "";
        }
        return switch (cell.getCellType()) {
            case STRING -> cell.getStringCellValue() == null ? "" : cell.getStringCellValue().trim();
            case BOOLEAN -> String.valueOf(cell.getBooleanCellValue());
            case FORMULA -> throw unsafeFile();
            default -> new DataFormatter().formatCellValue(cell).trim();
        };
    }
}
