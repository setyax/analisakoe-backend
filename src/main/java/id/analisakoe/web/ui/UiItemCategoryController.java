package id.analisakoe.web.ui;

import id.analisakoe.common.PageResponse;
import id.analisakoe.core.menu.MenuService;
import id.analisakoe.md.dto.ItemCategoryRequest;
import id.analisakoe.md.dto.ItemCategoryResponse;
import id.analisakoe.md.service.ItemCategoryService;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@RequestMapping("/ui/master/item-categories")
public class UiItemCategoryController {

    private final ItemCategoryService service;
    private final MenuService menuService;

    public UiItemCategoryController(ItemCategoryService service, MenuService menuService) {
        this.service = service;
        this.menuService = menuService;
    }

    @GetMapping
    public String list(@RequestParam(required = false) String q,
                       @RequestParam(defaultValue = "0") int page,
                       HttpSession session, Model model) {
        SessionUser user = (SessionUser) session.getAttribute(SessionInterceptor.SESSION_USER);
        // page negatif dari query string harus dibatasi di sini; PageRequest.of
        // akan melempar IllegalArgumentException dan berujung 500 bila dibiarkan.
        PageResponse<ItemCategoryResponse> data = service.list(
            q, PageRequest.of(Math.max(page, 0), 20, Sort.by("code")));
        model.addAttribute("user", user);
        model.addAttribute("pageTitle", "Item Categories");
        model.addAttribute("menus", menuService.buildTreeForUser(user.getPermissions()));
        model.addAttribute("categories", data);
        model.addAttribute("q", q);
        return "ui/master/item_categories/list";
    }

    @GetMapping("/new")
    public String newForm(HttpSession session, Model model) {
        model.addAttribute("user", (SessionUser) session.getAttribute(SessionInterceptor.SESSION_USER));
        model.addAttribute("pageTitle", "New Item Category");
        model.addAttribute("category", new ItemCategoryFormData());
        model.addAttribute("parents", service.listParents(null));
        model.addAttribute("isNew", true);
        return "ui/master/item_categories/form";
    }

    @PostMapping
    public String create(@Valid @ModelAttribute("category") ItemCategoryFormData form,
                         BindingResult binding,
                         HttpSession session, Model model, RedirectAttributes ra) {
        if (binding.hasErrors()) {
            return formView(session, model, form, true, "Periksa kembali input kategori item.");
        }
        try {
            service.create(new ItemCategoryRequest(form.getCode(), form.getName(), form.getParentId()));
            ra.addFlashAttribute("success", "Kategori item berhasil dibuat");
            return "redirect:/ui/master/item-categories";
        } catch (RuntimeException e) {
            return formView(session, model, form, true, e.getMessage());
        }
    }

    @GetMapping("/{id}/edit")
    public String editForm(@PathVariable Long id, HttpSession session, Model model) {
        ItemCategoryResponse c = service.get(id);
        ItemCategoryFormData f = new ItemCategoryFormData();
        f.setId(c.id());
        f.setCode(c.code());
        f.setName(c.name());
        f.setParentId(c.parentId());
        model.addAttribute("user", (SessionUser) session.getAttribute(SessionInterceptor.SESSION_USER));
        model.addAttribute("pageTitle", "Edit Item Category");
        model.addAttribute("category", f);
        model.addAttribute("parents", service.listParents(c.id()));
        model.addAttribute("isNew", false);
        return "ui/master/item_categories/form";
    }

    @PostMapping("/{id}")
    public String update(@PathVariable Long id,
                         @Valid @ModelAttribute("category") ItemCategoryFormData form,
                         BindingResult binding,
                         HttpSession session, Model model, RedirectAttributes ra) {
        if (binding.hasErrors()) {
            return formView(session, model, form, false, "Periksa kembali input kategori item.");
        }
        try {
            service.update(id, new ItemCategoryRequest(form.getCode(), form.getName(), form.getParentId()));
            ra.addFlashAttribute("success", "Kategori item berhasil diubah");
            return "redirect:/ui/master/item-categories";
        } catch (RuntimeException e) {
            return formView(session, model, form, false, e.getMessage());
        }
    }

    @DeleteMapping("/{id}")
    @ResponseBody
    public ResponseEntity<String> delete(@PathVariable Long id) {
        try {
            service.delete(id);
            return ResponseEntity.ok("");
        } catch (RuntimeException e) {
            return ResponseEntity.badRequest().body(e.getMessage() == null ? "Gagal menghapus kategori" : e.getMessage());
        }
    }

    private String formView(HttpSession session, Model model, ItemCategoryFormData form,
                            boolean isNew, String error) {
        model.addAttribute("user", (SessionUser) session.getAttribute(SessionInterceptor.SESSION_USER));
        model.addAttribute("pageTitle", isNew ? "New Item Category" : "Edit Item Category");
        model.addAttribute("category", form);
        model.addAttribute("parents", service.listParents(form.getId()));
        model.addAttribute("isNew", isNew);
        model.addAttribute("error", error);
        return "ui/master/item_categories/form";
    }

    public static class ItemCategoryFormData {
        private Long id;

        @NotBlank(message = "Kode wajib")
        @Size(max = 30, message = "Kode maksimal 30 karakter")
        @Pattern(regexp = "^[A-Za-z0-9_-]+$", message = "Kode hanya boleh huruf, angka, - dan _")
        private String code;

        @NotBlank(message = "Nama wajib")
        @Size(max = 200, message = "Nama maksimal 200 karakter")
        private String name;

        @Positive(message = "Parent tidak valid")
        private Long parentId;

        public Long getId() { return id; }
        public void setId(Long v) { this.id = v; }
        public String getCode() { return code; }
        public void setCode(String v) { this.code = v; }
        public String getName() { return name; }
        public void setName(String v) { this.name = v; }
        public Long getParentId() { return parentId; }
        public void setParentId(Long v) { this.parentId = v; }
    }
}
