package com.example.eyesofterapp.ui

import com.example.eyesofterapp.domain.model.Session

data class AuthUiState(
    val isLoading: Boolean = false,
    val error: String? = null,
    val session: Session? = null,
    /** La cuenta tiene verificación en dos pasos: se muestra el campo del código. */
    val pideCodigo: Boolean = false,
    /**
     * Sesión del tutor con hijos que comparten su cuenta: antes de entrar se pregunta
     * "¿Quién va a entrar?". No se guarda en el teléfono hasta que se elige.
     */
    val eligiendoPerfil: com.example.eyesofterapp.domain.model.Session? = null,
)