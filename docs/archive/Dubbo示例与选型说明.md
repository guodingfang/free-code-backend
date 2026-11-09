# Dubbo 示例与选型说明

> 2026-09-23 · free-code 服务端 · 技术选型备忘
> 结论一句话：**本文档给出 Dubbo 的最小可运行示例用于理解其形态；但本项目不引入 Dubbo —— 设计文档已定 OpenFeign，且当前跨服务调用的场景落在 Dubbo 的收益盲区。**

---

## 1. 背景与目标

### 1.1 动因

排查 Nacos / ZooKeeper / Eureka 注册中心选型时，Dubbo 作为「传统上以 ZooKeeper 为注册中心、官方现已推荐 Nacos」的 RPC 框架被提及，需要明确两件事：

1. Dubbo 的代码形态到底长什么样（与 Feign 的差异体现在哪些具体位置）；
2. 本项目是否应该引入。

### 1.2 核心结论（三条）

1. **形态差异的根源是「接口级 RPC」**：Dubbo 消费者与提供者共用**同一个 Java 接口类**，因此工程结构必然多出一个共享 api 模块。Feign 是 HTTP 声明式调用，无此约束。
2. **本项目不引入 Dubbo**：跨服务调用是低频、非核心路径（`DashboardServiceImpl.java:33-34`），Dubbo 的性能优势体现不出来，而接口强耦合、独立 20880 端口的运维成本是实打实的。
3. **ZooKeeper 无须一并考虑**：Dubbo 官方推荐注册中心已从 ZooKeeper 转向 Nacos，而本项目已在用 Nacos（`free-gateway/src/main/resources/application.yml:8-15`），不存在"为 Dubbo 补一套 ZK"的问题。另见 §7。

---

## 2. 现状基线

| 项 | 现状 |
| --- | --- |
| 技术栈 | Spring Boot **3.2.6** / Java **17** / Spring Cloud **2023.0.2** / Spring Cloud Alibaba **2023.0.1.2**（`pom.xml:10,29,34,37`） |
| Dubbo 依赖 | **零**。全仓无 `dubbo`、无 `org.apache.dubbo` 任何引用 |
| OpenFeign 依赖 | **零**（当前尚未引入），但**设计文档已选定** |
| 跨服务调用约定 | `docs/SpringCloud后端服务设计文档.md:70` —— "服务间**不直接依赖**（如需跨服务读数据，走 OpenFeign 或网关聚合），DB 独立" |
| 预留的接口聚合模块 | `free-api`（可选），定义为 "OpenFeign 客户端接口定义"（`docs/SpringCloud后端服务设计文档.md:78`、`:794`） |

**推论**：本项目在跨服务调用上的技术选型**已经关闭**（OpenFeign），引入 Dubbo 属于推翻既定设计，需要充分理由。

---

## 3. Dubbo 最小可运行示例

> ⚠️ 本章代码为**独立示例**，不属于本仓库代码，仅用于说明 Dubbo 的形态。版本号见 §6 的核实说明。

### 3.1 模块结构（与 Feign 的第一个差异）

```text
dubbo-demo/
├── demo-api/         # ① 接口定义（打成 jar，提供者与消费者都依赖）
├── demo-provider/    # ② 提供者：实现接口 + 暴露 Dubbo 服务
└── demo-consumer/    # ③ 消费者：注入接口代理 + 调用
```

**为什么必须多一个 `demo-api` 模块**：Dubbo 是**接口级 RPC**，消费者调用时用的是与提供者**完全相同的那个 Java 接口类**，接口必须抽出来共享。

对比 Feign：消费者只需知道 URL 与 DTO，接口可以各写各的。这一条差异直接决定了 —— **Dubbo 的接口变更必须两端同步发版**，而 Feign 只要 DTO 兼容即可。这也是设计文档预留 `free-api` 模块的原因（若走 Feign，该模块只承载 DTO + Feign 接口，不含服务端实现约束）。

### 3.2 ① demo-api —— 共享接口

```java
// demo-api/src/main/java/com/demo/api/UserDTO.java
package com.demo.api;

import java.io.Serializable;

public class UserDTO implements Serializable {   // ⚠️ 必须可序列化
    private static final long serialVersionUID = 1L;
    private Long id;
    private String username;
    // getter / setter 省略
}
```

```java
// demo-api/src/main/java/com/demo/api/UserFacade.java
package com.demo.api;

public interface UserFacade {
    UserDTO getById(Long id);
    int countAll();
}
```

> `serialVersionUID` 不是形式主义：**两端不一致会导致反序列化直接失败**，且报错信息通常难以定位到根因。

### 3.3 ② demo-provider —— 提供者

依赖：

```xml
<dependency>
    <groupId>org.apache.dubbo</groupId>
    <artifactId>dubbo-spring-boot-starter</artifactId>
    <version>3.3.0</version>
</dependency>
<dependency>
    <groupId>com.alibaba.nacos</groupId>
    <artifactId>nacos-client</artifactId>
</dependency>
<dependency>
    <groupId>com.demo</groupId>
    <artifactId>demo-api</artifactId>
    <version>1.0.0</version>
</dependency>
```

实现类：

```java
package com.demo.provider;

import com.demo.api.UserDTO;
import com.demo.api.UserFacade;
import org.apache.dubbo.config.annotation.DubboService;

@DubboService            // ← 关键：把实现暴露成 Dubbo 服务
public class UserFacadeImpl implements UserFacade {

    @Override
    public UserDTO getById(Long id) {
        UserDTO dto = new UserDTO();
        dto.setId(id);
        dto.setUsername("用户-" + id);
        return dto;
    }

    @Override
    public int countAll() {
        return 42;
    }
}
```

启动类：

```java
@SpringBootApplication
@EnableDubbo                                  // ← 开启 Dubbo 注解扫描
public class ProviderApplication {
    public static void main(String[] args) {
        SpringApplication.run(ProviderApplication.class, args);
    }
}
```

配置（`application.yml`）：

```yaml
server:
  port: 8081          # HTTP 端口（Dubbo 不用它，但 Spring Boot 需要）

dubbo:
  application:
    name: demo-provider
  registry:
    address: nacos://127.0.0.1:8848       # ← 注册到 Nacos
  protocol:
    name: dubbo                            # dubbo 协议，TCP 长连接
    port: 20880                            # ⚠️ RPC 通信端口，与 HTTP 端口无关
  scan:
    base-packages: com.demo.provider
```

> **注意 `20880`**：Dubbo 服务**不经过 HTTP**，它自己监听一个 TCP 端口。这是与 Feign 最直观的区别 —— Feign 复用 HTTP 端口，Dubbo 是独立端口 + 独立协议。

### 3.4 ③ demo-consumer —— 消费者

依赖同提供者（同样引 `demo-api`）。

```java
package com.demo.consumer;

import com.demo.api.UserDTO;
import com.demo.api.UserFacade;
import org.apache.dubbo.config.annotation.DubboReference;
import org.springframework.web.bind.annotation.*;

@RestController
public class UserController {

    @DubboReference                       // ← 关键：注入远程服务的代理对象
    private UserFacade userFacade;

    @GetMapping("/user/{id}")
    public UserDTO get(@PathVariable Long id) {
        // 这一行看起来是本地方法调用，实际发生了网络请求
        return userFacade.getById(id);
    }
}
```

```java
@SpringBootApplication
@EnableDubbo
public class ConsumerApplication {
    public static void main(String[] args) {
        SpringApplication.run(ConsumerApplication.class, args);
    }
}
```

```yaml
server:
  port: 8082

dubbo:
  application:
    name: demo-consumer
  registry:
    address: nacos://127.0.0.1:8848
  consumer:
    timeout: 3000       # 调用超时（毫秒）
    check: false        # ⚠️ 启动时不检查提供者是否存在，见 §4.2
```

### 3.5 运行时的调用链路

```text
1. 启动 Provider
   └─ Dubbo 监听 20880，把 com.demo.api.UserFacade 注册到 Nacos

2. 启动 Consumer
   └─ 向 Nacos 订阅 UserFacade，拿到 Provider 地址列表
   └─ @DubboReference 生成动态代理对象注入

3. 请求 http://localhost:8082/user/7
   └─ Consumer：代理把 getById(7) 序列化
   └─ 经 TCP 发往 Provider 的 20880
   └─ Provider：执行真实实现，结果序列化返回
   └─ Consumer：反序列化并返回
```

`@DubboReference` 注入的对象**不是 `UserFacadeImpl`**，而是一个代理。方法一调用即发生网络传输 —— **本地方法调用的写法，远程调用的代价**。超时、序列化失败、网络抖动都必须考虑。把 RPC 当本地调用写（循环调用、N+1 调用）是 Dubbo 上手最常见的翻车点。

---

## 4. 关键注解与常见坑

### 4.1 注解重名（Dubbo 3.x 已改名）

| 现用 | 老写法（已废弃） | 改名原因 |
| --- | --- | --- |
| `@DubboService` | `@Service` | 老注解全名为 `org.apache.dubbo.config.annotation.Service`，**与 Spring 的 `@Service` 重名**，IDE 自动导入极易导错 |
| `@DubboReference` | `@Reference` | 同上，易与 `@Autowired` 混淆 |

### 4.2 `check: false` 的作用

默认情况下消费者启动时会检查"提供者是否存在"，不存在则**启动失败**。本地开发与 CI 环境中（消费者先起、提供者后起）会直接崩，因此常设 `false` 让其先启动。

### 4.3 直连调试（绕过注册中心）

```java
@DubboReference(url = "dubbo://127.0.0.1:20880")
private UserFacade userFacade;
```

本地联调时跳过注册中心，避免调试 Nacos 连通性带来的干扰。

---

## 5. Dubbo 与 OpenFeign 对照

| 维度 | Dubbo | OpenFeign |
| --- | --- | --- |
| 调用方式 | **接口级 RPC**，需共享 api 模块 | **HTTP 声明式**，各自定义 |
| 底层协议 | dubbo 协议（TCP 长连接多路复用）/ Triple（HTTP/2） | HTTP/1.1（默认） |
| 性能 | 更高（长连接、二进制序列化、header 开销小） | 略低 |
| 序列化 | Hessian2 / Protobuf，**跨语言受限** | JSON，天然跨语言 |
| 网关穿透 | 传统 dubbo 协议**无法**穿过网关/防火墙（Triple 可以） | 天然友好 |
| 服务发现 | Nacos / ZooKeeper / Redis 等 | Spring Cloud LoadBalancer + Nacos |
| 依赖隔离 | **接口强耦合**，提供者改接口则消费者必须同步升级 | 契约松耦合，DTO 兼容即可 |
| 调试 | 需专用工具（telnet / Dubbo Admin） | 直接 `curl` |
| 学习与运维成本 | 高 | 低（本质就是 HTTP） |

> **Dubbo 3 的重要演进**：`Triple` 协议（基于 HTTP/2，兼容 gRPC）解决了老 dubbo 协议**穿不过网关与 Service Mesh** 的历史痛点。若将来在 K8s + Istio 中运行 Dubbo，必须使用 Triple 协议，老协议会被网格直接拦截。

---

## 6. 版本核实说明

示例中的版本号**未经本地构建验证**，落地前须核实：

| 依赖 | 示例值 | 核实要点 |
| --- | --- | --- |
| `dubbo-spring-boot-starter` | 3.3.0 | 是否与 Spring Boot **3.2.6** 兼容（Dubbo 3.2 起支持 Boot 3，具体小版本需对照官方兼容矩阵） |
| `nacos-client` | 未固定 | 应与 `spring-cloud-alibaba 2023.0.1.2`（`pom.xml:37`）的 BOM 对齐，避免与既有 Nacos 客户端版本冲突 |

---

## 7. 本项目结论

### 7.1 不引入 Dubbo

1. **收益不成立**。跨服务调用是 `DashboardServiceImpl` 取页面数量的**低频、非核心路径**（`DashboardServiceImpl.java:33-34` 注释已预告 "后续通过 OpenFeign 调用 free-page 服务"），Dubbo 的性能优势在此完全体现不出来。
2. **成本实在**。需拆 `free-api` 模块；接口强耦合导致改接口两端必须同步发版；多一个 20880 端口要纳管；调试需引入 Dubbo Admin。
3. **Dubbo 的甜区是「内部高并发 + 服务数量多」**（如电商的商品/库存/订单互相高频调用）。本项目当前是**三个服务 + 一个网关**，属于 Dubbo 的收益盲区。
4. **与网关架构的契合度**：`free-gateway` 是 Spring Cloud Gateway，Feign 走 HTTP，网关可直接路由与鉴权；Dubbo 走 TCP，网关需额外配置才能转发。

### 7.2 与 ZooKeeper 话题的收尾

Dubbo 传统上以 ZooKeeper 为注册中心，官方现已推荐 Nacos。因此常见的 "Dubbo + ZooKeeper" 组合属于**存量架构**。本项目已在用 Nacos，即便将来真需引入 Dubbo，也不存在"为 Dubbo 补一套 ZooKeeper"的问题。

### 7.3 何时应重新评估

- 跨服务调用从"低频聚合"演变为**高频核心链路**（如渲染服务被大量调用），且实测 Feign 的 HTTP 开销成为瓶颈；
- 服务数量增长到**十几个以上**，接口契约管理成本需要工具化（此时 Dubbo 的接口中心化反而成为优势）；
- 需要与既有 **Dubbo 体系（存量系统）** 打通。

**即便触发上述条件，也应先做性能实测**，而非凭框架优势直觉切换。

---

## 8. 参考

- `docs/SpringCloud后端服务设计文档.md:70,78,92,794` —— 跨服务调用选型（OpenFeign）与 `free-api` 模块定义
- `free-system/src/main/java/com/free/system/service/impl/DashboardServiceImpl.java:33-34` —— 当前唯一明确的跨服务调用需求点
- `pom.xml:10,29,34,37` —— 技术栈版本基线
