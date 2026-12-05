package org.example.entity;


import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("user")
public class User {

    @TableId(type = IdType.AUTO)
    private  long id;

    private String username;
    private String password;
    private String realName;

    private String role;

    /** 所属部门（第二阶段组织架构，可为空） */
    private Long deptId;

    private LocalDateTime createTime;







}
