package com.examsystem.modules.organization;

import com.examsystem.common.ApiResponse;
import com.examsystem.common.MetaFactory;
import com.examsystem.modules.organization.dto.AdminGrantsRequest;
import com.examsystem.modules.organization.dto.AssistUnbindRequest;
import com.examsystem.modules.organization.dto.CreateDepartmentRequest;
import com.examsystem.modules.organization.dto.CreateEmployeeRequest;
import com.examsystem.modules.organization.dto.CreateEmployeeResponse;
import com.examsystem.modules.organization.dto.DepartmentDto;
import com.examsystem.modules.organization.dto.EmployeeImportResponse;
import com.examsystem.modules.organization.dto.EmployeeSummaryDto;
import com.examsystem.modules.organization.dto.PagedEmployeesDto;
import com.examsystem.modules.organization.dto.ResetPasswordResponse;
import com.examsystem.modules.organization.dto.UpdateDepartmentRequest;
import com.examsystem.modules.organization.dto.UpdateEmployeeRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.Collections;
import java.util.List;

@RestController
@PreAuthorize("hasRole('ADMIN')")
public class OrganizationController {

    private final DepartmentService departmentService;
    private final EmployeeService employeeService;
    private final EmployeeImportService employeeImportService;
    private final CredentialDownloadService credentialDownloadService;
    private final MetaFactory metaFactory;

    public OrganizationController(
            DepartmentService departmentService,
            EmployeeService employeeService,
            EmployeeImportService employeeImportService,
            CredentialDownloadService credentialDownloadService,
            MetaFactory metaFactory
    ) {
        this.departmentService = departmentService;
        this.employeeService = employeeService;
        this.employeeImportService = employeeImportService;
        this.credentialDownloadService = credentialDownloadService;
        this.metaFactory = metaFactory;
    }

    @GetMapping("/departments")
    public ApiResponse<List<DepartmentDto>> listDepartments(
            @RequestParam(defaultValue = "tree") String format
    ) {
        return ApiResponse.ok(departmentService.listDepartments(format), metaFactory.build());
    }

    @PostMapping("/departments")
    public ResponseEntity<ApiResponse<DepartmentDto>> createDepartment(
            @Valid @RequestBody CreateDepartmentRequest request
    ) {
        DepartmentDto department = departmentService.createDepartment(request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(department, metaFactory.build()));
    }

    @PatchMapping("/departments/{id}")
    public ApiResponse<Object> updateDepartment(
            @PathVariable String id,
            @RequestBody UpdateDepartmentRequest request
    ) {
        departmentService.updateDepartment(id, request);
        return ApiResponse.ok(Collections.emptyMap(), metaFactory.build());
    }

    @GetMapping("/employees")
    public ApiResponse<PagedEmployeesDto> listEmployees(
            @RequestParam(required = false) String departmentId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize
    ) {
        return ApiResponse.ok(
                employeeService.listEmployees(departmentId, status, keyword, page, pageSize),
                metaFactory.build()
        );
    }

    @PostMapping("/employees")
    public ResponseEntity<ApiResponse<CreateEmployeeResponse>> createEmployee(
            @Valid @RequestBody CreateEmployeeRequest request
    ) {
        CreateEmployeeResponse response = employeeService.createEmployee(request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(response, metaFactory.build()));
    }

    @GetMapping("/employees/{id}")
    public ApiResponse<EmployeeSummaryDto> getEmployee(@PathVariable String id) {
        return ApiResponse.ok(employeeService.getEmployee(id), metaFactory.build());
    }

    @PatchMapping("/employees/{id}")
    public ApiResponse<Object> updateEmployee(
            @PathVariable String id,
            @RequestBody UpdateEmployeeRequest request
    ) {
        employeeService.updateEmployee(id, request);
        return ApiResponse.ok(Collections.emptyMap(), metaFactory.build());
    }

    @PostMapping("/employees/{id}/reset-password")
    public ApiResponse<ResetPasswordResponse> resetEmployeePassword(@PathVariable String id) {
        return ApiResponse.ok(employeeService.resetEmployeePassword(id), metaFactory.build());
    }

    @PostMapping("/employees/{id}/mini-program/unbind")
    public ApiResponse<Object> assistUnbind(@PathVariable String id, @Valid @RequestBody AssistUnbindRequest request) {
        employeeService.assistUnbind(id, request);
        return ApiResponse.ok(Collections.emptyMap(), metaFactory.build());
    }

    @PatchMapping("/employees/{id}/admin-grants")
    public ApiResponse<Object> updateAdminGrants(
            @PathVariable String id,
            @Valid @RequestBody AdminGrantsRequest request
    ) {
        employeeService.updateAdminGrants(id, request);
        return ApiResponse.ok(Collections.emptyMap(), metaFactory.build());
    }

    @GetMapping("/employees/import/template")
    public ResponseEntity<byte[]> downloadEmployeeTemplate() throws IOException {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=employees-template.xlsx")
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(employeeImportService.downloadTemplate());
    }

    @PostMapping("/employees/import/preview")
    public ApiResponse<EmployeeImportService.Preview> previewEmployees(@RequestParam("file") MultipartFile file) {
        return ApiResponse.ok(employeeImportService.preview(file), metaFactory.build());
    }

    @PostMapping("/employees/import")
    public ApiResponse<EmployeeImportResponse> importEmployees(
            @RequestParam("file") MultipartFile file, @RequestParam(defaultValue = "") String previewToken) {
        return ApiResponse.ok(employeeImportService.importEmployees(file, previewToken), metaFactory.build());
    }

    @GetMapping("/employees/credential-batches/{id}/download")
    public void downloadCredentialBatch(@PathVariable String id, HttpServletResponse response) throws IOException {
        credentialDownloadService.downloadCredentialBatch(id, bytes -> {
            response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
            response.setHeader("Cache-Control", "no-store");
            response.setHeader("Content-Disposition", "attachment; filename=\"credentials-" + id + ".xlsx\"");
            response.setContentLength(bytes.length);
            response.getOutputStream().write(bytes);
            response.flushBuffer();
        });
    }
}
