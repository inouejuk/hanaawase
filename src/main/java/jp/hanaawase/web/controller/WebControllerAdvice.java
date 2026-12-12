package jp.hanaawase.web.controller;

import org.springframework.beans.TypeMismatchException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.servlet.ModelAndView;

/** Never copy exception messages, SQL, parameters or stack traces to a response or log. */
@ControllerAdvice
public class WebControllerAdvice {
    @ExceptionHandler(jp.hanaawase.web.application.UpdateRejectedException.class)
    public ModelAndView rejected(jp.hanaawase.web.application.UpdateRejectedException failure) {
        return WebExceptionHandler.errorView(409).addObject("errorMessage", failure.getReason());
    }

    @ExceptionHandler(Exception.class)
    public ModelAndView failure(Exception failure) {
        int status = failure instanceof ErrorResponse error ? error.getStatusCode().value()
                : failure instanceof TypeMismatchException ? 400 : 500;
        return WebExceptionHandler.errorView(status);
    }
}
