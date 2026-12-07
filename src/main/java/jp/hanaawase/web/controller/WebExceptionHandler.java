package jp.hanaawase.web.controller;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.servlet.ModelAndView;

/** Servlet, MVC and Security errors share a fixed, non-sensitive HTML response. */
@Controller
public class WebExceptionHandler implements ErrorController {
    @RequestMapping("/error")
    public ModelAndView error(HttpServletRequest request) {
        Object attribute = request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE);
        int status = attribute instanceof Integer value && value >= 400 && value <= 599 ? value : 500;
        return errorView(status);
    }

    static ModelAndView errorView(int status) {
        String message = switch (status) {
            case 400 -> "入力内容を確認してください。";
            case 403 -> "送信内容を確認できません。起動画面を開き直してください。";
            case 404 -> "指定された画面またはデータが見つかりません。";
            case 409 -> "操作が競合したか、内容が古くなっています。現在の状態を確認してください。";
            case 503 -> "DBの準備が完了していないため、操作できません。";
            default -> "処理を完了できませんでした。起動画面で状態を確認してください。";
        };
        ModelAndView view = new ModelAndView("error");
        view.setStatus(HttpStatusCode.valueOf(status));
        view.addObject("errorStatus", status);
        view.addObject("errorMessage", message);
        return view;
    }
}
