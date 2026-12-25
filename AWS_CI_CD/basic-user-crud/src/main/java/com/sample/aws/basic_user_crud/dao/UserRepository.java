package com.sample.aws.basic_user_crud.dao;

import com.sample.aws.basic_user_crud.bo.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface UserRepository extends JpaRepository<User, String> {
}
