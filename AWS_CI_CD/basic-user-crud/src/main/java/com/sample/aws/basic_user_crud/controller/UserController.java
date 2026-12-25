package com.sample.aws.basic_user_crud.controller;

import com.sample.aws.basic_user_crud.bo.User;
import com.sample.aws.basic_user_crud.dao.UserRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/users")
public class UserController {

    private final UserRepository userRepository;

    public UserController(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    @GetMapping
    public String getUsers() {
        StringBuilder sb  = new StringBuilder();
        List<User> users = userRepository.findAll();
        users.forEach(user -> {
            sb.append(user.getUserId() + ", " + user.getUsername());
            sb.append("\n");
        });
        return sb.toString();
    }
}
