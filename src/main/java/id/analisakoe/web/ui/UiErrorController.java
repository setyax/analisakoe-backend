package id.analisakoe.web.ui;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.RequestMapping;

/** Halaman error HTML yang ramah, termasuk 403 dari otorisasi UI. */
@Controller
public class UiErrorController implements org.springframework.boot.web.servlet.error.ErrorController {

    @RequestMapping("/error")
    public String handle(HttpServletRequest request, Model model) {
        Object rawStatus = request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE);
        int status = rawStatus instanceof Integer ? (Integer) rawStatus : 500;
        Object rawMessage = request.getAttribute(RequestDispatcher.ERROR_MESSAGE);
        String message = rawMessage == null ? null : String.valueOf(rawMessage);

        String title;
        String fallback;
        switch (status) {
            case 403 -> {
                title = "Akses Ditolak";
                fallback = "Anda tidak memiliki izin untuk melakukan aksi ini. "
                        + "Jika Anda memakai akun demo, silakan login dengan akun yang memiliki akses tulis.";
            }
            case 404 -> {
                title = "Halaman Tidak Ditemukan";
                fallback = "Halaman yang Anda tuju tidak tersedia. Kembali ke dashboard untuk melanjutkan.";
            }
            default -> {
                title = "Terjadi Kesalahan";
                fallback = "Terjadi kesalahan pada sistem. Silakan coba lagi atau hubungi administrator.";
            }
        }

        model.addAttribute("status", status);
        model.addAttribute("error", title);
        model.addAttribute("message", message != null && !message.isBlank() ? message : fallback);
        return "ui/error/error";
    }
}
