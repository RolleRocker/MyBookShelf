// Login page logic. Kept out of login.html so the CSP can forbid inline scripts.
(function() {
    // If already logged in, redirect (the session itself is an HttpOnly cookie; a stale
    // hint just bounces back here after the app's first 401)
    localStorage.removeItem('token'); // left over from before cookie sessions
    if (localStorage.getItem('username')) {
        window.location.href = '/';
        return;
    }

    // Check if Google login is configured and load GIS
    fetch('/auth/config')
        .then(function(resp) { return resp.json(); })
        .then(function(config) {
            if (config.authRequired === false) {
                // Dev mode (AUTH_DISABLED=true): no login needed
                window.location.href = '/';
                return;
            }
            if (config.registrationOpen === false) {
                document.getElementById('register-tab').hidden = true;
            }
            if (config.googleClientId) {
                var script = document.createElement('script');
                script.src = 'https://accounts.google.com/gsi/client';
                script.async = true;
                script.defer = true;
                script.onload = function() {
                    google.accounts.id.initialize({
                        client_id: config.googleClientId,
                        callback: handleGoogleCredential
                    });
                    var container = document.getElementById('google-signin-container');
                    container.hidden = false;
                    document.getElementById('auth-divider').hidden = false;
                    google.accounts.id.renderButton(container, {
                        theme: 'outline',
                        size: 'large',
                        width: '100%',
                        text: 'signin_with'
                    });
                };
                document.head.appendChild(script);
            }
        })
        .catch(function() { /* Google login not available */ });

    window.handleGoogleCredential = function(response) {
        var errorDiv = document.getElementById('auth-error');
        errorDiv.style.display = 'none';

        fetch('/auth/google', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ credential: response.credential })
        })
        .then(function(resp) {
            return resp.json().then(function(data) {
                return { status: resp.status, data: data };
            });
        })
        .then(function(result) {
            if (result.status === 200 || result.status === 201) {
                localStorage.setItem('username', result.data.user.username);
                window.location.href = '/';
            } else {
                var msg = result.data.error || 'Google login failed';
                errorDiv.textContent = msg;
                errorDiv.style.display = 'block';
            }
        })
        .catch(function() {
            errorDiv.textContent = 'Network error. Please try again.';
            errorDiv.style.display = 'block';
        });
    };

    let mode = 'login';
    const loginTab = document.getElementById('login-tab');
    const registerTab = document.getElementById('register-tab');
    const submitBtn = document.getElementById('submit-btn');
    const form = document.getElementById('auth-form');
    const errorDiv = document.getElementById('auth-error');
    const passwordInput = document.getElementById('password');

    function setMode(newMode) {
        mode = newMode;
        loginTab.classList.toggle('active', mode === 'login');
        registerTab.classList.toggle('active', mode === 'register');
        submitBtn.textContent = mode === 'login' ? 'Login' : 'Register';
        passwordInput.autocomplete = mode === 'login' ? 'current-password' : 'new-password';
        errorDiv.style.display = 'none';
    }

    loginTab.addEventListener('click', function() { setMode('login'); });
    registerTab.addEventListener('click', function() { setMode('register'); });

    form.addEventListener('submit', function(e) {
        e.preventDefault();
        errorDiv.style.display = 'none';

        var username = document.getElementById('username').value.trim();
        var password = document.getElementById('password').value;

        if (!username || !password) {
            errorDiv.textContent = 'Please enter username and password';
            errorDiv.style.display = 'block';
            return;
        }

        var endpoint = mode === 'login' ? '/auth/login' : '/auth/register';

        fetch(endpoint, {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ username: username, password: password })
        })
        .then(function(resp) {
            return resp.json().then(function(data) {
                return { status: resp.status, data: data };
            });
        })
        .then(function(result) {
            if (result.status === 200 || result.status === 201) {
                localStorage.setItem('username', result.data.user.username);
                window.location.href = '/';
            } else {
                var msg = result.data.error || 'An error occurred';
                errorDiv.textContent = msg;
                errorDiv.style.display = 'block';
            }
        })
        .catch(function() {
            errorDiv.textContent = 'Network error. Please try again.';
            errorDiv.style.display = 'block';
        });
    });
})();
