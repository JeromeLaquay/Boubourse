export default defineNuxtConfig({
  devtools: { enabled: false },
  css: ['~/assets/main.css'],
  runtimeConfig: {
    public: {
      apiBase: 'http://localhost:8080/api',
    },
  },
})
