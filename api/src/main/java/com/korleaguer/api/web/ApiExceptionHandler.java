package com.korleaguer.api.web;

import com.korleaguer.api.BadRequestException;

import com.korleaguer.api.article.NewsNotFoundException;
import com.korleaguer.api.game.ClipLookupBusyException;
import com.korleaguer.api.game.GameNotFoundException;
import com.korleaguer.api.player.PlayerNotFoundException;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(PlayerNotFoundException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public ErrorResponse playerNotFound() {
        return new ErrorResponse("player not found");
    }

    @ExceptionHandler(GameNotFoundException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public ErrorResponse gameNotFound() {
        return new ErrorResponse("game not found");
    }

    @ExceptionHandler(NewsNotFoundException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public ErrorResponse newsNotFound() {
        return new ErrorResponse("news not found");
    }

    // 공 영상 주소를 밖에 묻는 조회가 꽉 찼다. 기다리게 하지 않고 바로 돌려보낸다(웹: '다시 눌러 주세요')
    @ExceptionHandler(ClipLookupBusyException.class)
    @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
    public ErrorResponse clipLookupBusy() {
        return new ErrorResponse("clip lookup busy, try again");
    }

    // 400은 모두 같은 모양({"error": ...})으로 돌려준다.
    @ExceptionHandler(BadRequestException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ErrorResponse badRequest(BadRequestException e) {
        return new ErrorResponse(e.getMessage());
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ErrorResponse missingParameter(MissingServletRequestParameterException e) {
        return new ErrorResponse("missing parameter: " + e.getParameterName());
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ErrorResponse invalidParameter(MethodArgumentTypeMismatchException e) {
        return new ErrorResponse("invalid parameter: " + e.getName());
    }
}
