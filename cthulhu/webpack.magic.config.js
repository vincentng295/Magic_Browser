// Single bundle for Magic Browser -> app/src/main/assets/cthulhu.js
const path = require("path");
module.exports = {
    optimization: {minimize: true},
    entry: {cthulhu: "./src/magic.js"},
    output: {
        filename: "[name].js",
        path: path.resolve(__dirname, "../app/src/main/assets"),
    },
    plugins: [],
    module: {},
};
