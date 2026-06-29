# Function as a Service (FaaS) Platform

## Overview

The Function as a Service (FaaS) Platform is a lightweight serverless-style application developed to understand how cloud-based function execution systems work internally. The platform allows users to submit and execute jobs through a web interface while the backend manages execution, job tracking, and status handling.

The project follows a modular frontend-backend architecture. The frontend was built using React and Vite to provide a simple and interactive user interface, while the backend was developed using Spring Boot and Java to handle APIs, execution workflows, and system management. Redis was integrated for efficient job/state handling and to simulate distributed system behavior.

The main objective of this project was to gain practical experience with REST APIs, asynchronous execution, frontend-backend communication, backend system design, and serverless computing concepts. The project also helped improve understanding of modular software architecture, debugging, dependency management, and Git/GitHub workflows.

---

# Features

- Dynamic function/job execution
- Frontend dashboard for interaction
- REST API-based backend services
- Job status tracking
- Health and metrics monitoring
- Redis integration
- Modular project structure

---

# Tech Stack

## Frontend
- React
- Vite
- JavaScript
- HTML/CSS

## Backend
- Spring Boot
- Java
- Maven

## Tools & Services
- Redis
- Git & GitHub
- VS Code

---

# Project Structure

```text
FAAS/
│
├── faas-frontend/     # React + Vite frontend
│
├── faas-platform/     # Spring Boot backend
│
└── report.md
